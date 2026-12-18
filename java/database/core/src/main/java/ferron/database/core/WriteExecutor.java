package ferron.database.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Validates a single batch before dispatch. Never retries a write. */
public final class WriteExecutor {
    private final WriteStrategy strategy;

    public WriteExecutor(WriteStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    public WriteResult execute(WritePlan plan, List<Object[]> rows, BooleanSupplier cancelled)
            throws WriteFailure {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(cancelled, "cancelled");
        int count = rows.size();
        WriteResult unsent = new WriteResult(0, 0, 0, 0, count);
        if (count == 0) return unsent;
        if (cancelled.getAsBoolean())
            throw new WriteFailure(WriteFailure.Reason.CANCELLED, unsent, null);
        if (!strategy.supports(plan))
            throw new WriteFailure(WriteFailure.Reason.UNSUPPORTED, unsent, null);

        List<Object[]> projected = new ArrayList<>(count);
        try {
            for (Object[] row : rows) projected.add(plan.project(row));
        } catch (IllegalArgumentException invalid) {
            throw new WriteFailure(WriteFailure.Reason.INVALID_ROW, unsent, invalid);
        }
        if (cancelled.getAsBoolean())
            throw new WriteFailure(WriteFailure.Reason.CANCELLED, unsent, null);

        WriteResult unknown = new WriteResult(0, 0, 0, count, 0);
        WriteResult result;
        try {
            result = strategy.write(plan, Collections.unmodifiableList(projected), cancelled);
        } catch (WriteFailure failure) {
            if (failure.result.total() == count) throw failure;
            throw new WriteFailure(WriteFailure.Reason.INVALID_RESULT, unknown, failure);
        } catch (RuntimeException unexpected) {
            throw new WriteFailure(WriteFailure.Reason.WRITE, unknown, unexpected);
        }
        boolean caller = plan.transaction == WritePlan.Transaction.CALLER_MANAGED;
        if (result == null || result.total() != count ||
                (caller ? result.pending : result.committed) != count)
            throw new WriteFailure(WriteFailure.Reason.INVALID_RESULT, unknown, null);
        return result;
    }
}
