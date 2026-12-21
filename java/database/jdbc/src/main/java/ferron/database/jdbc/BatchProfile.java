package ferron.database.jdbc;

/** Optional elapsed times for one synchronous batch writer. Counts successful calls only. */
public final class BatchProfile {
    private long prepare, bind, add, execute, commit;
    private long rows, batches, commits;
    private long input, rate, maxExecute;

    public void received(long nanos) { input += nanos; }
    public void rateChecked(long nanos) { rate += nanos; }

    public void prepared(long nanos) { prepare += nanos; }
    void bound(long nanos) { bind += nanos; }
    void added(long nanos) { add += nanos; rows++; }
    void executed(long nanos) {
        execute += nanos;
        maxExecute = Math.max(maxExecute, nanos);
        batches++;
    }
    void committed(long nanos) { commit += nanos; commits++; }

    @Override public String toString() {
        return "rows=" + rows + " batches=" + batches + " commits=" + commits
                + " prepareNs=" + prepare + " bindNs=" + bind + " addBatchNs=" + add
                + " executeBatchNs=" + execute + " commitNs=" + commit
                + " getRowNs=" + input + " rateNs=" + rate + " maxExecuteBatchNs=" + maxExecute;
    }
}
