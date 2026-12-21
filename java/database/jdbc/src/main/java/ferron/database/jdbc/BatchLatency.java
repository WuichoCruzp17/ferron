package ferron.database.jdbc;

import java.util.Arrays;

/** Per-writer reference. Keep the healthy rate across reductions so recovery is measurable. */
final class BatchLatency {
    private final double[] samples = new double[5];
    private int collected;
    private double nanosPerRow;

    boolean ready(long elapsed, int rows) {
        if (collected == samples.length) return true;
        samples[collected++] = (double) elapsed / rows;
        if (collected == samples.length) {
            Arrays.sort(samples);
            nanosPerRow = samples[samples.length / 2];
        }
        return false;
    }

    boolean slow(long elapsed, int rows) {
        return elapsed >= Math.max(100_000_000d, 2 * nanosPerRow * rows);
    }

    boolean recovered(long elapsed, int rows) {
        return elapsed <= Math.max(40_000_000d, 1.25 * nanosPerRow * rows);
    }

    void learn(long elapsed, int rows) {
        nanosPerRow += ((double) elapsed / rows - nanosPerRow) / 8;
    }
}
