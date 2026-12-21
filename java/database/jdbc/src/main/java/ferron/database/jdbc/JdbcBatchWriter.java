package ferron.database.jdbc;

import ferron.database.core.*;
import java.sql.*;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import static ferron.database.core.WriteFailure.Reason.*;

/**
 * Write on an exclusively borrowed connection. One execute call is one
 * transaction boundary for writer-managed plans, irrespective of batch size.
 * The owner must discard connections with uncertain transaction state.
 */
public final class JdbcBatchWriter implements WriteStrategy, BeforeFirstWrite, AutoCloseable {
    /** Bind a 1-based parameter, returning false to use the target SQL type instead. */
    @FunctionalInterface
    public interface ParameterBinder {
        boolean bind(PreparedStatement statement, int parameter, Object value) throws SQLException;
    }

    // Opt in only for an exclusively owned session with an explicit close boundary.
    private boolean reuse;
    private BatchProfile profile;

    public BatchProfile enableBatchProfile() {
        if (!batch) throw new IllegalStateException("Requires BATCH mode");
        if (profile == null) profile = new BatchProfile();
        return profile;
    }
    private PreparedStatement retained;
    private WritePlan previous;

    public void enableStatementReuse() { reuse = true; }

    private boolean dedicated;
    private boolean idleManual;

    /** Exclusive connection until close. Keep manual mode between successful commits only. */
    public void enableDedicatedSession() {
        enableStatementReuse();
        dedicated = true;
    }

    @Override public void close() throws SQLException {
        try {
            closeStatement();
        } finally {
            if (idleManual) {
                idleManual = false;
                connection.setAutoCommit(true);
            }
        }
    }

    private void closeStatement() throws SQLException {
        PreparedStatement old = retained;
        previous = null;
        retained = null;
        if (old != null) old.close();
    }

    private KeySql keyed;
    void configure(KeySql keyed) { this.keyed = keyed; }

    private ParameterBinder binder;
    public void setParameterBinder(ParameterBinder binder) { this.binder = binder; }

    private Action initialization;
    @Override public void beforeFirstWrite(Action action) { initialization = action; }

    private final Connection connection;
    private int batchSize;
    private AdaptiveBatchSize adaptive;

    /** Opt in before writing. Applies to executeBatch only, independently of profiling. */
    public void enableAdaptiveBatches() {
        setAdaptiveStrategy(AdaptiveStrategy.BALANCED);
    }

    /** Configure before writing. Switching strategy resets feedback but preserves the configured cap. */
    public void setAdaptiveStrategy(AdaptiveStrategy strategy) {
        Objects.requireNonNull(strategy, "strategy");
        if (!batch && strategy != AdaptiveStrategy.OFF) throw new IllegalStateException("Requires BATCH mode");
        if (adaptive != null) {
            if (adaptive.strategy == strategy) return;
            batchSize = adaptive.maximum();
        }
        adaptive = strategy == AdaptiveStrategy.OFF ? null : new AdaptiveBatchSize(batchSize, strategy);
    }

    /** Cap each executeBatch call without changing the transaction boundary. */
    public void limitBatchSize(int limit) {
        if (!batch || limit < 1) throw new IllegalArgumentException("Expected a positive JDBC batch limit");
        if (adaptive != null) {
            adaptive.limit(limit);
            batchSize = adaptive.size();
        } else {
            batchSize = Math.min(batchSize, limit);
        }
    }
    private final boolean batch;
    private final JdbcBindings bindings;

    public JdbcBatchWriter(Connection connection, int batchSize, int... sqlTypes) {
        this(connection, batchSize, true, sqlTypes);
    }

    JdbcBatchWriter(Connection connection, int batchSize, boolean batch, int[] sqlTypes) {
        this.batch = batch;
        this.connection = Objects.requireNonNull(connection, "connection");
        if (batchSize < 1 || sqlTypes.length == 0)
            throw new IllegalArgumentException("Expected a positive batch size and target SQL types");
        this.batchSize = batchSize;
        this.bindings = new JdbcBindings(sqlTypes);
    }

    @Override public boolean supports(WritePlan plan) {
        return (keyed == null || keyed.supports(plan)) && plan.columns.size() == bindings.width();
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }

    private void bindRow(PreparedStatement statement, Object[] row) throws SQLException {
        if (keyed == null) bindings.bind(statement, row, binder);
        else bindings.bind(statement, row, null, keyed.order);
    }

    private void flush(PreparedStatement statement, int size) throws SQLException {
        boolean observe = adaptive != null && size == batchSize;
        boolean timed = profile != null || (observe && adaptive.strategy.latency);
        long start = timed ? System.nanoTime() : 0;
        int[] counts = statement.executeBatch();
        long elapsed = timed ? System.nanoTime() - start : 0;
        if (profile != null) profile.executed(elapsed);
        if (counts == null || counts.length != size) throw new SQLException("Unexpected batch length");
        for (int count : counts) {
            if (count != 1 && (keyed != null || count != Statement.SUCCESS_NO_INFO))
                throw new SQLException("Unexpected write update count");
        }
        statement.clearBatch();
        if (observe) {
            adaptive.record(elapsed);
            batchSize = adaptive.size();
        }
    }

    @Override public WriteResult write(WritePlan plan, List<Object[]> rows,
                                       BooleanSupplier cancelled) throws WriteFailure {
        int total = rows.size();
        boolean own = plan.transaction == WritePlan.Transaction.WRITER_MANAGED;
        WriteResult unsent = new WriteResult(0, 0, 0, 0, total);
        boolean keep = reuse && own;
        String sql = null;
        try {
            if (retained != null && (!keep || previous != plan || initialization != null || retained.isClosed()))
                close();
            if (connection.getAutoCommit() != (own && !idleManual) || !supports(plan))
                throw new WriteFailure(UNSUPPORTED, unsent, null);
            if (keyed != null) {
                for (Object[] row : rows) if (!keyed.valid(row))
                    throw new WriteFailure(INVALID_ROW, unsent, null);
            }
            if (retained == null) {
                DatabaseMetaData meta = connection.getMetaData();
                if ((batch && !meta.supportsBatchUpdates()) || !meta.supportsTransactions())
                    throw new WriteFailure(UNSUPPORTED, unsent, null);
                sql = keyed != null ? keyed.sql : InsertSql.build(plan, JdbcDialect.detect(meta));
            }
        } catch (SQLException e) {
            throw new WriteFailure(WRITE, unsent, e);
        } catch (IllegalArgumentException e) {
            throw new WriteFailure(UNSUPPORTED, unsent, e);
        }

        int sent = 0;
        int acknowledged = 0;
        boolean started = false;
        boolean committing = false;
        try {
            checkCancelled(cancelled);
            if (own) {
                if (!idleManual) connection.setAutoCommit(false);
                idleManual = false;
                started = true;
            }
            if (initialization != null && total > 0) {
                initialization.run();
                initialization = null;
                checkCancelled(cancelled);
            }
            if (keep && retained == null) {
                retained = connection.prepareStatement(sql);
                previous = plan;
            }
            try (PreparedStatement temporary = keep ? null : connection.prepareStatement(sql)) {
                PreparedStatement statement = keep ? retained : temporary;
                if (batch) {
                    Iterator<Object[]> source = rows.iterator();
                    while (sent < total) {
                        int size = Math.min(batchSize, total - sent);
                        for (int i = 0; i < size; i++) {
                            checkCancelled(cancelled);
                            Object[] row = source.next();
                            if (profile == null) {
                                bindRow(statement, row);
                                statement.addBatch();
                            } else {
                                long start = System.nanoTime();
                                bindRow(statement, row);
                                long bound = System.nanoTime();
                                statement.addBatch();
                                profile.added(System.nanoTime() - bound);
                                profile.bound(bound - start);
                            }
                        }
                        checkCancelled(cancelled);
                        sent += size;
                        flush(statement, size);
                        acknowledged = sent;
                    }
                } else {
                    for (Object[] row : rows) {
                        checkCancelled(cancelled);
                        bindRow(statement, row);
                        checkCancelled(cancelled);
                        sent++;
                        if (statement.executeUpdate() != 1)
                            throw new SQLException("Unexpected write update count");
                        acknowledged = sent;
                    }
                }
            }
            checkCancelled(cancelled);
            if (!own) return new WriteResult(0, total, 0, 0, 0);
            committing = true;
            long start = profile == null ? 0 : System.nanoTime();
            connection.commit();
            if (profile != null) profile.committed(System.nanoTime() - start);
        } catch (SQLException | RuntimeException failure) {
            try { closeStatement(); }
            catch (SQLException | RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            WriteFailure.Reason reason = committing ? COMMIT :
                    failure instanceof CancellationException ? CANCELLED : WRITE;
            int pending = own ? 0 : acknowledged;
            int rolledBack = 0;
            if (started) {
                // Switching auto-commit on can commit outstanding work. Only
                // restore it after a successful rollback, never on rollback failure.
                try {
                    connection.rollback();
                    if (!committing) rolledBack = sent;
                    connection.setAutoCommit(true);
                } catch (SQLException | RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw new WriteFailure(reason, new WriteResult(0, pending, rolledBack,
                    sent - pending - rolledBack, total - sent), failure);
        }

        WriteResult committed = new WriteResult(total, 0, 0, 0, 0);
        if (dedicated) {
            idleManual = true;
            return committed;
        }
        try {
            connection.setAutoCommit(true);
        } catch (SQLException | RuntimeException cleanup) {
            throw new WriteFailure(WRITE, committed, cleanup);
        }
        return committed;
    }
}
