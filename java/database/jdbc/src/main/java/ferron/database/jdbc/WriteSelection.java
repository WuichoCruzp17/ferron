package ferron.database.jdbc;

import ferron.database.core.*;
import java.sql.*;
import java.util.*;

/** Select once per plan, before any DML. The selected strategy owns all writes. */
public final class WriteSelection {
    public enum Mode { AUTO, JDBC, BATCH, BULK }

    /** Providers only inspect capabilities here. Never send rows or close the borrowed handle. */
    public interface BulkProvider<T> {
        default boolean automatic() { return true; }
        Class<T> api();
        WriteStrategy probe(Connection owner, T api, WritePlan plan, int[] types, int batchSize)
                throws SQLException;
    }

    public enum Reason { EXPLICIT, BULK_AVAILABLE, DRIVER_BATCH, INDIVIDUAL_ONLY }

    public final Reason reason;
    public final Mode mode;
    public final WriteStrategy strategy;

    private WriteSelection(Mode mode, WriteStrategy strategy, Mode requested) {
        reason = requested != Mode.AUTO ? Reason.EXPLICIT : mode == Mode.BULK ? Reason.BULK_AVAILABLE
                : mode == Mode.BATCH ? Reason.DRIVER_BATCH : Reason.INDIVIDUAL_ONLY;
        this.mode = mode;
        this.strategy = strategy;
    }

    private static <T> WriteStrategy probe(BulkProvider<T> provider, Connection c, WritePlan plan,
                                           int[] types, int size) throws SQLException {
        Class<T> api = provider.api();
        T handle;
        if (api.isInstance(c)) handle = api.cast(c);
        else {
            if (!c.isWrapperFor(api)) return null;
            handle = c.unwrap(api);
        }
        return handle == null ? null : provider.probe(c, handle, plan, types.clone(), size);
    }

    public static WriteSelection select(Connection c, WritePlan plan, int[] types, int size,
                                        Mode requested, Iterable<? extends BulkProvider<?>> providers)
            throws SQLException {
        return select(c, plan, types, size, requested, providers, false, false);
    }

    public static WriteSelection keyed(Connection c, WritePlan plan, int[] types, int size, Mode mode,
                                       KeySql.Operation operation, String keys) throws SQLException {
        if (mode == Mode.BULK) throw new SQLFeatureNotSupportedException("BULK requires INSERT");
        WriteSelection choice = select(c, plan, types, size, mode, Collections.emptyList());
        DatabaseMetaData md = c.getMetaData();
        ((JdbcBatchWriter)choice.strategy).configure(new KeySql(plan, JdbcDialect.detect(md),
                md.getDatabaseProductName(), operation, keys));
        return choice;
    }

    private static boolean unsupported(SQLException failure) {
        return failure instanceof SQLFeatureNotSupportedException || "0A000".equals(failure.getSQLState());
    }

    public static WriteSelection select(Connection c, WritePlan plan, int[] types, int size,
                                        Mode requested, Iterable<? extends BulkProvider<?>> providers,
                                        boolean streaming, boolean truncate) throws SQLException {
        Objects.requireNonNull(requested);
        if (streaming && (plan.transaction != WritePlan.Transaction.WRITER_MANAGED
                || requested == Mode.JDBC || requested == Mode.BATCH))
            throw new SQLFeatureNotSupportedException("Streaming requires dedicated BULK");
        DatabaseMetaData md = c.getMetaData();
        if (size <= 0 || types.length != plan.columns.size() || !md.supportsTransactions()
                || c.getAutoCommit() != (plan.transaction == WritePlan.Transaction.WRITER_MANAGED))
            throw new SQLFeatureNotSupportedException("Incompatible transaction or field mapping");

        if (requested == Mode.AUTO || requested == Mode.BULK) {
            for (BulkProvider<?> provider : providers) {
                try {
                    if (requested == Mode.AUTO && !provider.automatic()) continue;
                    WriteStrategy candidate = probe(provider, c, plan, types, size);
                    if (candidate != null && candidate.supports(plan)
                            && (!streaming || candidate instanceof StreamingWrite)
                            && (!truncate || candidate instanceof BeforeFirstWrite))
                        return new WriteSelection(Mode.BULK, candidate, requested);
                } catch (SQLException error) {
                    if (!unsupported(error)) throw error;
                } catch (NoClassDefFoundError | AbstractMethodError absent) {
                    // Optional driver API unavailable. No data has been sent.
                }
            }
            if (requested == Mode.BULK || streaming)
                throw new SQLFeatureNotSupportedException("No compatible BULK adapter");
        }
        boolean batch = false;
        if (requested != Mode.JDBC) {
            try { batch = md.supportsBatchUpdates(); }
            catch (SQLException error) {
                if (!unsupported(error)) throw error;
            } catch (AbstractMethodError absent) {
                // Legacy driver without a batch capability method.
            }
            if (!batch && requested == Mode.BATCH)
                throw new SQLFeatureNotSupportedException("Driver does not support BATCH");
        }
        return new WriteSelection(batch ? Mode.BATCH : Mode.JDBC,
                new JdbcBatchWriter(c, size, batch, types), requested);
    }
}
