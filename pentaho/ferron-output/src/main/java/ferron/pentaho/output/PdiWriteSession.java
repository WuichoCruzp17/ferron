package ferron.pentaho.output;

import ferron.database.core.*;
import ferron.database.jdbc.*;
import java.util.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.pentaho.di.core.database.Database;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.database.map.DatabaseConnectionMap;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.core.variables.VariableSpace;
import org.pentaho.di.trans.Trans;

/** One session per step copy. The step must propagate failures to PDI. */
public final class PdiWriteSession implements AutoCloseable, WriteStrategy {
    private final Database database;
    private WriteStrategy writer;
    private int[] sqlTypes;
    private int batchSize;
    private final WritePlan.Transaction transaction;
    private boolean closed;
    private boolean failed;

    private PdiWriteSession(Database database, JdbcBatchWriter writer, boolean shared) {
        this.database = database;
        this.writer = writer;
        transaction = shared ? WritePlan.Transaction.CALLER_MANAGED
                             : WritePlan.Transaction.WRITER_MANAGED;
    }

    public static PdiWriteSession open(Trans trans, VariableSpace variables, String partition,
                                       String reference, int batchSize, int... types)
            throws KettleException {
        return openSession(trans, variables, partition, reference, batchSize, types, null, null);
    }

    private TextLimit[] textLimits;

    TextLimit[] textLimits() { return textLimits; }

    static PdiWriteSession openMapped(Trans trans, VariableSpace variables, String partition,
            FerronOutputMeta step, int batchSize, String schema, String table,
            org.pentaho.di.core.row.ValueMetaInterface[] fields) throws KettleException {
        String reference = step.getDatabaseMeta().getName();
        TableMetadataCache.Lookup lookup = new TableMetadataCache.Lookup(variables.environmentSubstitute(reference),
                schema, table, step.getFieldStream(), step.getFieldDatabase(), fields);
        return openSession(trans, variables, partition, reference, batchSize, new int[fields.length], lookup, step);
    }

    private static PdiWriteSession openSession(Trans trans, VariableSpace variables, String partition,
            String reference, int batchSize, int[] types, TableMetadataCache.Lookup lookup, FerronOutputMeta step)
            throws KettleException {
        if (batchSize < 1 || types == null || types.length == 0)
            throw new IllegalArgumentException("Expected a positive batch size and SQL types");
        boolean shared = trans.getTransMeta().isUsingUniqueConnections();
        String group = shared ? trans.getTransactionId() : null;
        if (shared && (group == null || group.trim().isEmpty()))
            throw new KettleException("PDI transaction ID required for shared connections");

        DatabaseMeta meta = ConnectionResolver.resolve(trans, variables, reference);
        Database db = new Database(trans, meta);
        db.shareVariablesWith(variables);
        try {
            if (shared) {
                synchronized (trans) {
                    try {
                        db.connect(group, partition);
                    } catch (KettleException | RuntimeException | LinkageError error) {
                        // PDI registers a new group before loading the driver.
                        // Only remove our own empty registration on failure.
                        DatabaseConnectionMap map = DatabaseConnectionMap.getInstance();
                        if (db.getConnection() == null && map.getDatabase(group, partition, db) == db)
                            map.removeConnection(group, partition, db);
                        throw error;
                    }
                }
            } else {
                db.connect(partition);
            }
            Connection connection = db.getConnection();
            if (connection == null || connection.getAutoCommit() == shared)
                throw new SQLException("Unexpected transaction mode");
            TextLimit[] limits = null;
            if (lookup != null && step.lengths.enabled && !step.lengths.targets.isEmpty()) {
                DestinationColumn[] columns = lookup.resolveColumns(connection, step.cache, step.truncateTable());
                limits = lookup.textLimits(connection, columns);
                for (int i = 0; i < columns.length; i++) types[i] = columns[i].type;
            } else if (lookup != null) {
                types = lookup.resolve(connection, step.cache, step.truncateTable());
            }
            PdiWriteSession session = new PdiWriteSession(db, new JdbcBatchWriter(connection, batchSize, types), shared);
            session.textLimits = limits;
            session.sqlTypes = types.clone();
            session.batchSize = batchSize;
            return session;
        } catch (Exception | LinkageError error) {
            // Kettle exceptions can contain connection strings or credentials.
            KettleException failure = new KettleException(error instanceof TableMetadataCache.Changed
                    ? "Destination metadata changed. Refresh metadata and save the transformation."
                    : driverMissing(error)
                    ? "JDBC driver unavailable" + driverHint(meta) + ". Install the matching driver in Pentaho and restart PDI."
                    : "Cannot open the PDI database connection. Check variables, driver, transaction settings, target columns and SELECT permission.");
            if (!shared && db.getConnection() != null) {
                try { db.closeConnectionOnly(); }
                catch (KettleException cleanup) {
                    failure.addSuppressed(new KettleException("Connection cleanup failed"));
                }
            }
            throw failure;
        }
    }

    private static String driverHint(DatabaseMeta meta) {
        String driver = meta.getDriverClass();
        return driver != null && driver.matches("[a-zA-Z0-9_.$]+") ? " (" + driver + ")" : "";
    }

    private static boolean driverMissing(Throwable error) {
        for (Throwable e = error; e != null; e = e.getCause()) {
            if (e instanceof ClassNotFoundException || e instanceof LinkageError) return true;
        }
        return false;
    }

    WriteSelection selectKeyed(WritePlan plan, FerronOutputMeta m) throws KettleException {
        try {
            WriteSelection choice = WriteSelection.keyed(database.getConnection(), plan, sqlTypes, batchSize,
                    m.mode, m.operation, m.keys);
            writer = choice.strategy;
            return choice;
        } catch (IllegalArgumentException e) { throw new KettleException(e.getMessage()); }
        catch (SQLException e) { throw new KettleException("Cannot select keyed JDBC mode", e); }
    }

    WriteSelection select(WritePlan plan, WriteSelection.Mode mode, boolean streaming, boolean truncate)
            throws KettleException {
        WriteSelection choice = choose(database.getConnection(), plan, sqlTypes, batchSize, mode, streaming, truncate);
        writer = choice.strategy;
        if (writer instanceof JdbcBatchWriter && transaction == WritePlan.Transaction.WRITER_MANAGED)
            ((JdbcBatchWriter)writer).enableDedicatedSession();
        return choice;
    }

    static WriteSelection choose(Connection connection, WritePlan plan, int[] sqlTypes, int batchSize,
                                 WriteSelection.Mode mode, boolean streaming, boolean truncate) throws KettleException {
        try {
            List<WriteSelection.BulkProvider<?>> providers = new ArrayList<>();
            if (mode == WriteSelection.Mode.AUTO || mode == WriteSelection.Mode.BULK)
                for (WriteSelection.BulkProvider<?> provider : ServiceLoader.load(
                        WriteSelection.BulkProvider.class, PdiWriteSession.class.getClassLoader()))
                    providers.add(provider);
            return WriteSelection.select(connection, plan, sqlTypes, batchSize, mode, providers, streaming, truncate);
        } catch (SQLException | ServiceConfigurationError | LinkageError error) {
            if (streaming) throw new KettleException("Streaming requires a dedicated compatible BULK writer. Clear stream options for automatic JDBC selection.");
            throw new KettleException("Cannot select " + mode + ". Check transaction, driver and installed adapters.");
        }
    }

    void limitBatchSize(String value) throws KettleException {
        if (value == null || value.trim().isEmpty()) return;
        try {
            ((JdbcBatchWriter)writer).limitBatchSize(Integer.parseInt(value.trim()));
        } catch (IllegalArgumentException invalid) {
            throw new KettleException("FERRON_JDBC_BATCH_LIMIT must be a positive integer");
        }
    }

    void setAdaptiveStrategy(AdaptiveStrategy strategy) {
        ((JdbcBatchWriter)writer).setAdaptiveStrategy(strategy);
    }

    BatchProfile enableBatchProfile() {
        return ((JdbcBatchWriter)writer).enableBatchProfile();
    }

    void configureParameters(org.pentaho.di.core.row.ValueMetaInterface[] fields) {
        if (writer instanceof JdbcBatchWriter)
            ((JdbcBatchWriter)writer).setParameterBinder(
                    new PdiParameterBinder(database.getDatabaseMeta(), fields, sqlTypes));
    }

    void truncateBeforeFirstWrite(WritePlan plan) throws KettleException {
        if (!(writer instanceof BeforeFirstWrite))
            throw new KettleException("Selected writer cannot truncate before loading");
        Connection c = database.getConnection();
        ((BeforeFirstWrite)writer).beforeFirstWrite(() -> {
            if (c.getAutoCommit()) throw new SQLException("Expected an active transaction");
            String target = Destination.qualifiedName(c, plan.schema, plan.table);
            try (java.sql.Statement statement = c.createStatement()) {
                statement.executeUpdate("TRUNCATE TABLE " + target);
            }
        });
    }

    StreamingWrite.Stream openStream(int commitRows, int bufferKiB, boolean binary, boolean doubleBuffer) throws KettleException {
        if (transaction != WritePlan.Transaction.WRITER_MANAGED || !(writer instanceof StreamingWrite))
            throw new KettleException("Streaming requires a compatible BULK writer and a dedicated connection");
        try { return ((StreamingWrite)writer).openStream(commitRows, bufferKiB, binary, doubleBuffer); }
        catch (Exception e) { throw new KettleException("Cannot open COPY stream. Check driver, commit interval and supported column types. For numeric/decimal use CSV."); }
    }

    String catalog() {
        try { return database.getConnection().getCatalog(); }
        catch (SQLException | RuntimeException ignored) { return null; }
    }

    public WritePlan.Transaction transaction() { return transaction; }

    @Override public boolean supports(WritePlan plan) {
        return !closed && !failed && plan.transaction == transaction && writer.supports(plan);
    }

    @Override public WriteResult write(WritePlan plan, List<Object[]> rows, BooleanSupplier cancelled)
            throws WriteFailure {
        if (!supports(plan))
            throw new WriteFailure(WriteFailure.Reason.UNSUPPORTED,
                    new WriteResult(0, 0, 0, 0, rows.size()), null);
        try {
            return writer.write(plan, rows, cancelled);
        } catch (WriteFailure | RuntimeException e) {
            failed = true;
            throw e;
        }
    }

    @Override public void close() throws KettleException {
        if (closed) return;
        closed = true;
        // PDI owns grouped connections until the transformation finishes.
        // disconnect() can implicitly commit a non-grouped connection.
        try {
            if (writer instanceof JdbcBatchWriter) ((JdbcBatchWriter)writer).close();
        } catch (SQLException failure) {
            throw new KettleException("Cannot close Ferron JDBC statement", failure);
        } finally {
            if (transaction == WritePlan.Transaction.WRITER_MANAGED) database.closeConnectionOnly();
        }
    }
}
