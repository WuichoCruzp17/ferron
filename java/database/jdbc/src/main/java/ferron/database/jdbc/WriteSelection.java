package ferron.database.jdbc;

import ferron.database.core.*;
import java.sql.*;
import java.util.*;

/** Select once per plan, before any DML. The selected strategy owns all writes. */
public final class WriteSelection {
    public enum Mode { AUTO, JDBC, BATCH, BULK }

    /** Providers only inspect capabilities here. Never send rows or close the borrowed handle. */
    public interface BulkProvider<T> {
        Class<T> api();
        WriteStrategy probe(Connection owner, T api, WritePlan plan, int[] types, int batchSize)
                throws SQLException;
    }

    public final Mode mode;
    public final WriteStrategy strategy;

    private WriteSelection(Mode mode, WriteStrategy strategy) {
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
        Objects.requireNonNull(requested);
        DatabaseMetaData md = c.getMetaData();
        if (size <= 0 || types.length != plan.columns.size() || !md.supportsTransactions()
                || c.getAutoCommit() != (plan.transaction == WritePlan.Transaction.WRITER_MANAGED))
            throw new SQLFeatureNotSupportedException("Incompatible transaction or field mapping");

        if (requested == Mode.AUTO || requested == Mode.BULK) {
            for (BulkProvider<?> provider : providers) {
                try {
                    WriteStrategy candidate = probe(provider, c, plan, types, size);
                    if (candidate != null && candidate.supports(plan))
                        return new WriteSelection(Mode.BULK, candidate);
                } catch (SQLFeatureNotSupportedException | NoClassDefFoundError | AbstractMethodError absent) {
                    // Optional driver API unavailable. No data has been sent.
                }
            }
            if (requested == Mode.BULK)
                throw new SQLFeatureNotSupportedException("No compatible BULK adapter");
        }
        boolean batch = false;
        if (requested != Mode.JDBC) {
            try { batch = md.supportsBatchUpdates(); }
            catch (SQLFeatureNotSupportedException unsupported) { batch = false; }
            if (!batch && requested == Mode.BATCH)
                throw new SQLFeatureNotSupportedException("Driver does not support BATCH");
        }
        return new WriteSelection(batch ? Mode.BATCH : Mode.JDBC,
                new JdbcBatchWriter(c, size, batch, types));
    }
}
