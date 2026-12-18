package ferron.database.core;

import java.util.List;
import java.util.function.BooleanSupplier;

/** A single insert strategy. Connection ownership stays with the adapter. */
public interface WriteStrategy {
    /** Capability check only. Must not write or change transaction state. */
    boolean supports(WritePlan plan);

    /** Rows are in target column order. Treat cell values as read-only.
     * Check cancellation during execution and before commit. On failure
     * report the disposition of every row, including unattempted rows.
     * Never commit or roll back a caller-managed transaction. */
    WriteResult write(WritePlan plan, List<Object[]> rows, BooleanSupplier cancelled)
            throws WriteFailure;
}
