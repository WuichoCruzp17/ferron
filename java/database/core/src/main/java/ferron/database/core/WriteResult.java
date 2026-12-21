package ferron.database.core;

/** Mutually exclusive counts for one input batch, measured at return time. */
public final class WriteResult {
    public final int committed;
    public final int pending;
    public final int rolledBack;
    public final int unknown;
    public final int unsent;

    public WriteResult(int committed, int pending, int rolledBack, int unknown, int unsent) {
        if (committed < 0 || pending < 0 || rolledBack < 0 || unknown < 0 || unsent < 0)
            throw new IllegalArgumentException("Negative row count");
        this.committed = committed;
        this.pending = pending;
        this.rolledBack = rolledBack;
        this.unknown = unknown;
        this.unsent = unsent;
    }

    public long total() {
        return (long) committed + pending + rolledBack + unknown + unsent;
    }
}
