package ferron.database.jdbc;

/** Per-writer feedback. The transaction size and the number of pending PDI rows never change. */
final class AdaptiveBatchSize {
    private static final long SLOW_NS = 100_000_000L;
    private static final long FAST_NS = 40_000_000L;
    private int maximum;
    private int fast;
    private int current;

    AdaptiveBatchSize(int maximum) {
        this.maximum = current = maximum;
    }

    void limit(int cap) {
        maximum = Math.min(maximum, cap);
        current = Math.min(current, maximum);
    }

    int size() { return current; }

    void observe(long elapsedNs, long usedHeap, long maxHeap) {
        if (elapsedNs >= SLOW_NS || usedHeap >= maxHeap - maxHeap / 10) {
            current = Math.max(Math.min(128, maximum), current / 2);
            fast = 0;
        } else if (elapsedNs <= FAST_NS && usedHeap < maxHeap - maxHeap / 4 && current < maximum) {
            if (++fast == 3) {
                current = (int)Math.min(maximum, 2L * current);
                fast = 0;
            }
        } else {
            fast = 0;
        }
    }
}
