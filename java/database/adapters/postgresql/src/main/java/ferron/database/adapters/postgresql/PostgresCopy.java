package ferron.database.adapters.postgresql;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import ferron.database.jdbc.BeforeFirstWrite;
import java.io.*;
import java.lang.reflect.Method;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Optional pgJDBC API. Loading this provider must work without a PostgreSQL driver. */
public final class PostgresCopy implements WriteSelection.BulkProvider<Object> {
    @Override @SuppressWarnings("unchecked")
    public Class<Object> api() {
        try {
            return (Class<Object>)Class.forName("org.postgresql.PGConnection", false, getClass().getClassLoader());
        } catch (ClassNotFoundException absent) {
            return (Class<Object>)(Class<?>)Unavailable.class;
        }
    }
    private interface Unavailable {}

    @Override public WriteStrategy probe(Connection owner, Object pg, WritePlan plan, int[] types, int size)
            throws SQLException {
        for (int type : types) if (!CopyCsv.supported(type)) return null;
        try {
            Method getCopy = api().getMethod("getCopyAPI");
            Method copy = getCopy.getReturnType().getMethod("copyIn", String.class, InputStream.class);
            Object manager = getCopy.invoke(pg);
            if (manager == null) return null;
            return new Writer(owner, plan, types, input -> (Long)copy.invoke(manager, sql(plan), input)) {
                @Override public StreamingWrite.Stream openStream(int commitRows) throws Exception {
                    return openStream(commitRows, 256);
                }

                @Override public StreamingWrite.Stream openStream(int commitRows, int bufferKiB) throws Exception {
                    return openStream(commitRows, bufferKiB, false, false);
                }

                @Override public StreamingWrite.Stream openStream(int commitRows, int bufferKiB,
                        boolean binary, boolean doubleBuffer) throws Exception {
                    if (plan.transaction != WritePlan.Transaction.WRITER_MANAGED)
                        throw new IllegalStateException("Dedicated connection required");
                    return new CopyStream(owner, CopyStream.channel(manager, getCopy.getReturnType(), sql(plan, binary), this::initializeOnce),
                            types, commitRows, bufferKiB, binary, doubleBuffer);
                }
            };
        } catch (NoSuchMethodException absent) {
            return null;
        } catch (ReflectiveOperationException failure) {
            throw new SQLException("Cannot initialize PostgreSQL COPY", failure);
        }
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    static String sql(WritePlan plan) {
        return sql(plan, false);
    }

    private static String sql(WritePlan plan, boolean binary) {
        StringJoiner columns = new StringJoiner(",");
        for (WritePlan.Column c : plan.columns) columns.add(quote(c.target));
        return "COPY " + (plan.schema == null ? "" : quote(plan.schema) + ".") +
                quote(plan.table) + " (" + columns + ") FROM STDIN WITH (FORMAT " +
                (binary ? "BINARY" : "CSV") + ", ENCODING 'UTF8')";
    }

    interface Transfer { long send(InputStream input) throws Exception; }

    static class Writer implements WriteStrategy, StreamingWrite, BeforeFirstWrite {
        private Action initialization;
        @Override public void beforeFirstWrite(Action action) { initialization = action; }
        final void initializeOnce() throws SQLException {
            if (initialization != null) {
                initialization.run();
                initialization = null;
            }
        }

        @Override public StreamingWrite.Stream openStream(int commitRows) throws Exception {
            throw new UnsupportedOperationException();
        }
        private final Connection owner;
        private final WritePlan plan;
        private final int[] types;
        private final Transfer transfer;

        Writer(Connection owner, WritePlan plan, int[] types, Transfer transfer) {
            this.owner = owner;
            this.plan = plan;
            this.types = types.clone();
            this.transfer = transfer;
        }

        @Override public boolean supports(WritePlan candidate) { return candidate == plan; }

        @Override public WriteResult write(WritePlan candidate, List<Object[]> rows,
                                           BooleanSupplier cancelled) throws WriteFailure {
            int n = rows.size();
            boolean own = plan.transaction == WritePlan.Transaction.WRITER_MANAGED;
            boolean started = false, sent = false, committing = false;
            try {
                if (!supports(candidate) || owner.getAutoCommit() != own)
                    throw new WriteFailure(WriteFailure.Reason.UNSUPPORTED, new WriteResult(0,0,0,0,n), null);
                byte[] payload = CopyCsv.encode(rows, types, cancelled);
                if (cancelled.getAsBoolean()) throw new CancellationException();
                if (own) {
                    owner.setAutoCommit(false);
                    started = true;
                }
                if (n > 0) initializeOnce();
                if (cancelled.getAsBoolean()) throw new CancellationException();
                sent = true;
                if (transfer.send(new ByteArrayInputStream(payload)) != n)
                    throw new SQLException("Unexpected PostgreSQL COPY count");
                if (cancelled.getAsBoolean()) throw new CancellationException();
                if (!own) return new WriteResult(0,n,0,0,0);
                committing = true;
                owner.commit();
            } catch (WriteFailure e) {
                throw e;
            } catch (Exception e) {
                int rolledBack = 0;
                if (started) {
                    try {
                        owner.rollback();
                        if (!committing && sent) rolledBack = n;
                        owner.setAutoCommit(true);
                    } catch (SQLException | RuntimeException cleanup) { e.addSuppressed(cleanup); }
                }
                WriteFailure.Reason reason = committing ? WriteFailure.Reason.COMMIT :
                        e instanceof CancellationException ? WriteFailure.Reason.CANCELLED : WriteFailure.Reason.WRITE;
                throw new WriteFailure(reason, new WriteResult(0,0,rolledBack,
                        sent ? n - rolledBack : 0, sent ? 0 : n), e);
            }
            WriteResult result = new WriteResult(n,0,0,0,0);
            try { owner.setAutoCommit(true); }
            catch (SQLException | RuntimeException e) { throw new WriteFailure(WriteFailure.Reason.WRITE, result, e); }
            return result;
        }
    }
}
