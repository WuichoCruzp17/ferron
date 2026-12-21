package ferron.database.adapters.sqlserver;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Microsoft JDBC is optional. Resolve all required methods before selecting BULK. */
public final class SqlServerBulk implements WriteSelection.BulkProvider<Object> {
    private static final String PKG = "com.microsoft.sqlserver.jdbc.";
    private interface Missing {}

    @Override @SuppressWarnings("unchecked")
    public Class<Object> api() {
        try { return (Class<Object>)Class.forName(PKG+"SQLServerConnection",false,getClass().getClassLoader()); }
        catch (ClassNotFoundException absent) { return (Class<Object>)(Class<?>)Missing.class; }
    }

    static String quote(String id) { return "[" + id.replace("]", "]]") + "]"; }

    @Override public WriteStrategy probe(Connection owner, Object driver, WritePlan plan, int[] types, int size)
            throws SQLException {
        if (plan.transaction != WritePlan.Transaction.WRITER_MANAGED) return null;
        for (int type : types) if (!BulkRows.supported(type)) return null;
        String table = (plan.schema == null ? "" : quote(plan.schema)+".") + quote(plan.table);
        StringJoiner columns = new StringJoiner(",");
        for (WritePlan.Column column : plan.columns) columns.add(quote(column.target));
        Api api;
        try { api = new Api(driver.getClass().getClassLoader()); }
        catch (ClassNotFoundException | NoSuchMethodException absent) { return null; }
        int[] precision = new int[types.length], scale = new int[types.length];
        try (Statement statement = owner.createStatement();
             ResultSet r = statement.executeQuery("SELECT TOP (0) "+columns+" FROM "+table)) {
            ResultSetMetaData md = r.getMetaData();
            for (int i=0; i<types.length; i++) {
                if (md.isAutoIncrement(i+1) || md.getColumnType(i+1) != types[i]) return null;
                precision[i] = md.getPrecision(i+1);
                scale[i] = md.getScale(i+1);
            }
        }
        return new Writer(owner, plan, () -> api.open(driver,table,size,plan), types.clone(),precision,scale);
    }

    interface Factory { Transfer open() throws Exception; }
    interface Transfer extends AutoCloseable { void send(BulkRows rows) throws Exception; }

    private static final class Api {
        final Constructor<?> copy, options;
        final Method destination, configure, mapping, write, batch, transaction, constraints, triggers, nulls;
        final Class<?> data;
        Api(ClassLoader loader) throws ClassNotFoundException, NoSuchMethodException {
            Class<?> bulk = loader.loadClass(PKG+"SQLServerBulkCopy");
            Class<?> opts = loader.loadClass(PKG+"SQLServerBulkCopyOptions");
            data = loader.loadClass(PKG+"ISQLServerBulkData");
            copy = bulk.getConstructor(Connection.class);
            options = opts.getConstructor();
            destination = bulk.getMethod("setDestinationTableName",String.class);
            configure = bulk.getMethod("setBulkCopyOptions",opts);
            mapping = bulk.getMethod("addColumnMapping",int.class,String.class);
            write = bulk.getMethod("writeToServer",data);
            batch = opts.getMethod("setBatchSize",int.class);
            transaction = opts.getMethod("setUseInternalTransaction",boolean.class);
            constraints = opts.getMethod("setCheckConstraints",boolean.class);
            triggers = opts.getMethod("setFireTriggers",boolean.class);
            nulls = opts.getMethod("setKeepNulls",boolean.class);
        }

        Transfer open(Object driver,String table,int size,WritePlan plan) throws Exception {
            Object opts = options.newInstance();
            batch.invoke(opts,size);
            transaction.invoke(opts,false);
            constraints.invoke(opts,true);
            triggers.invoke(opts,true);
            nulls.invoke(opts,true);
            AutoCloseable handle = (AutoCloseable)copy.newInstance(driver);
            try {
                destination.invoke(handle,table);
                configure.invoke(handle,opts);
                for (int i=0; i<plan.columns.size(); i++)
                    mapping.invoke(handle,i+1,plan.columns.get(i).target);
                return new Transfer() {
                    public void send(BulkRows rows) throws Exception {
                        write.invoke(handle,Proxy.newProxyInstance(data.getClassLoader(),new Class<?>[]{data},rows));
                    }
                    public void close() throws Exception { handle.close(); }
                };
            } catch (Exception e) {
                try { handle.close(); } catch (Exception cleanup) { e.addSuppressed(cleanup); }
                throw e;
            }
        }
    }

    static final class Writer implements WriteStrategy {
        private final Connection owner;
        private final WritePlan plan;
        private final Factory factory;
        private final int[] types, precision, scale;

        Writer(Connection owner, WritePlan plan, Factory factory, int[] types, int[] precision, int[] scale) {
            this.owner=owner;
            this.plan=plan;
            this.factory=factory;
            this.types=types;
            this.precision=precision;
            this.scale=scale;
        }

        @Override public boolean supports(WritePlan candidate) { return candidate==plan; }

        @Override public WriteResult write(WritePlan candidate,List<Object[]> rows,BooleanSupplier cancelled)
                throws WriteFailure {
            int n = rows.size();
            boolean started=false, sent=false, committing=false;
            try {
                if (!supports(candidate) || !owner.getAutoCommit())
                    throw new WriteFailure(WriteFailure.Reason.UNSUPPORTED,new WriteResult(0,0,0,0,n),null);
                if (cancelled.getAsBoolean()) throw new CancellationException();
                BulkRows data = new BulkRows(plan,types,precision,scale,rows,cancelled);
                owner.setAutoCommit(false);
                started=true;
                try (Transfer transfer = factory.open()) {
                    sent=true;
                    transfer.send(data);
                    if (data.read()!=n) throw new SQLException("Incomplete bulk input");
                }
                if (cancelled.getAsBoolean()) throw new CancellationException();
                committing=true;
                owner.commit();
            } catch (WriteFailure e) {
                throw e;
            } catch (Exception e) {
                int rolledBack=0;
                if (started) {
                    try {
                        owner.rollback();
                        if (!committing && sent) rolledBack=n;
                        owner.setAutoCommit(true);
                    } catch (SQLException | RuntimeException cleanup) { e.addSuppressed(cleanup); }
                }
                WriteFailure.Reason reason = committing ? WriteFailure.Reason.COMMIT :
                        cancelled.getAsBoolean() || e instanceof CancellationException
                                ? WriteFailure.Reason.CANCELLED : WriteFailure.Reason.WRITE;
                throw new WriteFailure(reason,new WriteResult(0,0,rolledBack,sent?n-rolledBack:0,sent?0:n),e);
            }
            WriteResult result = new WriteResult(n,0,0,0,0);
            try { owner.setAutoCommit(true); }
            catch (SQLException | RuntimeException e) { throw new WriteFailure(WriteFailure.Reason.WRITE,result,e); }
            return result;
        }
    }
}
