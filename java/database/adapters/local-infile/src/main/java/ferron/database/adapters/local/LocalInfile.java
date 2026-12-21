package ferron.database.adapters.local;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.io.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Driver-specific policy with a shared, transactional LOCAL stream implementation. */
public abstract class LocalInfile implements WriteSelection.BulkProvider<Object> {
    private final String connectionClass;
    protected LocalInfile(String connectionClass) { this.connectionClass = connectionClass; }

    private interface Missing {}
    @Override @SuppressWarnings("unchecked")
    public Class<Object> api() {
        try { return (Class<Object>)Class.forName(connectionClass, false, getClass().getClassLoader()); }
        catch (ClassNotFoundException absent) { return (Class<Object>)(Class<?>)Missing.class; }
    }

    protected abstract boolean allowed(Object driver) throws ReflectiveOperationException;

    protected final Object call(Object target, String name) throws ReflectiveOperationException {
        return target.getClass().getMethod(name).invoke(target);
    }

    @Override public WriteStrategy probe(Connection owner, Object driver, WritePlan plan, int[] types, int size)
            throws SQLException {
        if (plan.transaction != WritePlan.Transaction.WRITER_MANAGED) return null;
        for (int type : types) if (!LoadData.supported(type)) return null;
        Method setter;
        try {
            if (!allowed(driver)) return null;
            try (Statement stmt = owner.createStatement()) {
                setter = stmt.getClass().getMethod("setLocalInfileInputStream", InputStream.class);
                if (!Modifier.isPublic(setter.getDeclaringClass().getModifiers())) return null;
            }
        } catch (NoSuchMethodException | IllegalAccessException absent) {
            return null;
        } catch (ReflectiveOperationException failure) {
            throw new SQLException("Cannot inspect LOCAL driver settings", failure);
        }
        try (PreparedStatement ps = owner.prepareStatement(
                "SELECT @@global.local_infile, ENGINE FROM information_schema.TABLES " +
                "WHERE TABLE_SCHEMA=COALESCE(?,DATABASE()) AND TABLE_NAME=?")) {
            ps.setString(1, plan.schema);
            ps.setString(2, plan.table);
            try (ResultSet r = ps.executeQuery()) {
                if (!r.next() || !r.getBoolean(1) || !"InnoDB".equalsIgnoreCase(r.getString(2)) || r.next())
                    return null;
            }
        }
        return new Loader(owner, plan, setter);
    }

    private static final class Loader implements WriteStrategy {
        private final Connection owner;
        private final WritePlan plan;
        private final Method setter;
        private final String sql;

        Loader(Connection owner, WritePlan plan, Method setter) {
            this.owner = owner;
            this.plan = plan;
            this.setter = setter;
            this.sql = LoadData.sql(plan);
        }

        @Override public boolean supports(WritePlan candidate) { return plan == candidate; }

        @Override public WriteResult write(WritePlan candidate, List<Object[]> rows,
                BooleanSupplier cancelled) throws WriteFailure {
            int n = rows.size();
            boolean started = false, sent = false, committing = false;
            try {
                if (!supports(candidate) || !owner.getAutoCommit())
                    throw new WriteFailure(WriteFailure.Reason.UNSUPPORTED, new WriteResult(0,0,0,0,n), null);
                ByteBuffer bytes = LoadData.encode(rows, plan.columns.size(), cancelled);
                ByteArrayInputStream input = new ByteArrayInputStream(bytes.array(), bytes.position(), bytes.remaining());
                owner.setAutoCommit(false);
                started = true;
                try (Statement stmt = owner.createStatement()) {
                    setter.invoke(stmt, input);
                    if (cancelled.getAsBoolean()) throw new CancellationException();
                    sent = true;
                    int count = stmt.executeUpdate(sql);
                    if (count != n || input.available() != 0 || stmt.getWarnings() != null)
                        throw new SQLException("LOCAL count mismatch or server warning");
                    try (ResultSet warnings = stmt.executeQuery("SHOW COUNT(*) WARNINGS")) {
                        if (!warnings.next() || warnings.getLong(1) != 0)
                            throw new SQLException("LOCAL warnings");
                    }
                }
                if (cancelled.getAsBoolean()) throw new CancellationException();
                committing = true;
                owner.commit();
            } catch (WriteFailure e) {
                throw e;
            } catch (Exception e) {
                int rolledBack = 0;
                if (started) {
                    try {
                        owner.rollback();
                        if (sent && !committing) rolledBack = n;
                        owner.setAutoCommit(true);
                    } catch (SQLException | RuntimeException cleanup) { e.addSuppressed(cleanup); }
                }
                WriteFailure.Reason reason = committing ? WriteFailure.Reason.COMMIT :
                        e instanceof CancellationException ? WriteFailure.Reason.CANCELLED : WriteFailure.Reason.WRITE;
                throw new WriteFailure(reason, new WriteResult(0,0,rolledBack,sent ? n-rolledBack : 0,sent ? 0 : n),e);
            }
            WriteResult result = new WriteResult(n,0,0,0,0);
            try { owner.setAutoCommit(true); }
            catch (SQLException | RuntimeException e) { throw new WriteFailure(WriteFailure.Reason.WRITE,result,e); }
            return result;
        }
    }
}
