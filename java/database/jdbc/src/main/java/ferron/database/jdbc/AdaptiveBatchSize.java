package ferron.database.jdbc;

/** Per-writer feedback. The transaction size and the number of pending PDI rows never change. */
final class AdaptiveBatchSize {
    private static final long SLOW_NS = 100_000_000L;
    private static final long FAST_NS = 40_000_000L;
    private static final int LATENCY_STREAK = 3;
    private static final int PRESSURE_STREAK = 2;
    private static final int SETTLING_SENDS = 4;
    private int slow, pressure, settling;
    private int maximum;
    private int fast;
    private int current;

    AdaptiveBatchSize(int maximum) {
        this.maximum = current = maximum;
    }

    void limit(int cap) {
        maximum = Math.min(maximum, cap);
        resize(Math.min(current, maximum));
    }

    int size() { return current; }

    private void resize(int next) {
        if (next != current) {
            current = next;
            settling = SETTLING_SENDS;
        }
        slow = fast = pressure = 0;
    }

    private void shrink() {
        resize(Math.max(Math.min(128, maximum), current / 2));
    }

    void observe(long elapsedNs, long usedHeap, long maxHeap) {
        // Sustained heap pressure takes precedence even while latency feedback is paused.
        pressure = usedHeap >= maxHeap - maxHeap / 10 ? pressure + 1 : 0;
        if (pressure >= PRESSURE_STREAK) {
            shrink();
            return;
        }
        if (settling > 0) {
            settling--;
            return;
        }
        slow = elapsedNs >= SLOW_NS ? slow + 1 : 0;
        fast = current < maximum && elapsedNs <= FAST_NS && usedHeap < maxHeap - maxHeap / 4
                ? fast + 1 : 0;
        if (slow >= LATENCY_STREAK) shrink();
        else if (fast >= LATENCY_STREAK) resize((int)Math.min(maximum, 2L * current));
    }
}
