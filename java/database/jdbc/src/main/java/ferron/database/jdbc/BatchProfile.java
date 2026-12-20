package ferron.database.jdbc;

/** Optional elapsed times for one synchronous batch writer. Counts successful calls only. */
public final class BatchProfile {
    private long prepare, bind, add, execute, commit;
    private long rows, batches, commits;

    public void prepared(long nanos) { prepare += nanos; }
    void bound(long nanos) { bind += nanos; }
    void added(long nanos) { add += nanos; rows++; }
    void executed(long nanos) { execute += nanos; batches++; }
    void committed(long nanos) { commit += nanos; commits++; }

    @Override public String toString() {
        return "rows=" + rows + " batches=" + batches + " commits=" + commits
                + " prepareNs=" + prepare + " bindNs=" + bind + " addBatchNs=" + add
                + " executeBatchNs=" + execute + " commitNs=" + commit;
    }
}
