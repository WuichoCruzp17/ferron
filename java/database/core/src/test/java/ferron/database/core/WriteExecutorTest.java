package ferron.database.core;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;
import static ferron.database.core.WriteFailure.Reason.*;
import static ferron.database.core.WritePlan.Transaction.*;

class WriteExecutorTest {
    private final List<WritePlan.Column> columns = new ArrayList<>(Arrays.asList(
            new WritePlan.Column(1, "name"), new WritePlan.Column(0, "id")));
    private final WritePlan plan = new WritePlan(null, "customers", columns, WRITER_MANAGED);
    private final List<Object[]> rows = Arrays.asList(new Object[]{1, null}, new Object[]{2, "C"});
    private final FakeStrategy strategy = new FakeStrategy();
    private final WriteExecutor executor = new WriteExecutor(strategy);

    private static final class FakeStrategy implements WriteStrategy {
        int calls;
        boolean supported = true;
        WriteFailure failure;
        WriteResult result = new WriteResult(2, 0, 0, 0, 0);
        List<Object[]> received;

        public boolean supports(WritePlan plan) { return supported; }

        public WriteResult write(WritePlan plan, List<Object[]> rows, BooleanSupplier cancelled)
                throws WriteFailure {
            calls++;
            received = rows;
            if (failure != null) throw failure;
            return result;
        }
    }

    @Test void mapsInTargetOrderAndKeepsNulls() throws WriteFailure {
        columns.clear();
        assertThrows(UnsupportedOperationException.class, plan.columns::clear);
        assertEquals(2, executor.execute(plan, rows, () -> false).committed);
        assertArrayEquals(new Object[]{null, 1}, strategy.received.get(0));
        assertArrayEquals(new Object[]{"C", 2}, strategy.received.get(1));
    }

    @Test void rejectsAmbiguousMappings() {
        assertThrows(IllegalArgumentException.class, () -> new WritePlan.Column(-1, "id"));
        assertThrows(IllegalArgumentException.class, () -> new WritePlan.Column(0, " "));
        columns.add(new WritePlan.Column(3, "id"));
        assertThrows(IllegalArgumentException.class, () -> new WritePlan("s", "t", columns, WRITER_MANAGED));
        assertThrows(IllegalArgumentException.class, () -> new WritePlan(null, "t", Collections.emptyList(), WRITER_MANAGED));
    }

    @Test void skipsEmptyInput() throws WriteFailure {
        assertEquals(0, executor.execute(plan, Collections.emptyList(), () -> false).total());
        assertEquals(0, strategy.calls);
    }

    @Test void rejectsWholeBatchBeforeSending() {
        rows.set(1, new Object[]{2});
        WriteFailure e = assertThrows(WriteFailure.class, () -> executor.execute(plan, rows, () -> false));
        assertEquals(INVALID_ROW, e.reason);
        assertEquals(2, e.result.unsent);
        assertEquals(0, strategy.calls);
    }

    @Test void unsupportedDoesNotDispatch() {
        strategy.supported = false;
        assertEquals(UNSUPPORTED, assertThrows(WriteFailure.class,
                () -> executor.execute(plan, rows, () -> false)).reason);
        assertEquals(0, strategy.calls);
    }

    @Test void cancellationBeforeDispatch() {
        assertEquals(CANCELLED, assertThrows(WriteFailure.class,
                () -> executor.execute(plan, rows, () -> true)).reason);
        assertEquals(0, strategy.calls);
    }

    @Test void callerOwnsCommit() throws WriteFailure {
        WritePlan external = new WritePlan("s", "t", columns, CALLER_MANAGED);
        strategy.result = new WriteResult(0, 2, 0, 0, 0);
        assertEquals(2, executor.execute(external, rows, () -> false).pending);
        assertEquals(INVALID_RESULT, assertThrows(WriteFailure.class,
                () -> executor.execute(plan, rows, () -> false)).reason);
    }

    @Test void neverRetriesUnknownCommit() {
        strategy.failure = new WriteFailure(COMMIT, new WriteResult(1, 0, 0, 1, 0), null);
        assertSame(strategy.failure, assertThrows(WriteFailure.class,
                () -> executor.execute(plan, rows, () -> false)));
        assertEquals(1, strategy.calls);
    }

    @Test void preservesRollbackAndUnsentCounts() {
        strategy.failure = new WriteFailure(CANCELLED, new WriteResult(0, 0, 1, 0, 1), null);
        assertSame(strategy.failure, assertThrows(WriteFailure.class,
                () -> executor.execute(plan, rows, () -> false)));
        assertEquals(1, strategy.calls);
    }

    @Test void inconsistentCountsAreUnknown() {
        assertThrows(IllegalArgumentException.class, () -> new WriteResult(-1,0,0,0,0));
        strategy.result = new WriteResult(1,0,0,0,0);
        WriteFailure e = assertThrows(WriteFailure.class, () -> executor.execute(plan, rows, () -> false));
        assertEquals(INVALID_RESULT, e.reason);
        assertEquals(2, e.result.unknown);
    }
}
