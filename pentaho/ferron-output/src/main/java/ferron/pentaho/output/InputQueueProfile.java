package ferron.pentaho.output;

/** Per-step observations only. Queue depth is a snapshot, not a blocking indicator. */
final class InputQueueProfile {
    private int untilSample;
    private long samples, empty, depthSum, peak, slowCalls, slowNs, maxNs;

    // Coprime with the usual 800-row transaction to sample different positions.
    boolean sampleDue() {
        if (untilSample-- > 0) return false;
        untilSample = 256;
        return true;
    }

    void sample(int depth) {
        samples++;
        if (depth == 0) empty++;
        depthSum += depth;
        peak = Math.max(peak, depth);
    }

    void received(long nanos) {
        maxNs = Math.max(maxNs, nanos);
        if (nanos >= 1_000_000L) {
            slowCalls++;
            slowNs += nanos;
        }
    }

    @Override public String toString() {
        return "queueSamples=" + samples + " emptySamples=" + empty
                + " depthSum=" + depthSum + " peakDepth=" + peak
                + " slowReads=" + slowCalls + " slowReadNs=" + slowNs + " maxReadNs=" + maxNs;
    }
}
