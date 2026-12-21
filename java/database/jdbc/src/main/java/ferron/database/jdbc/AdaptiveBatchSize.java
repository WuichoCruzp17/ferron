package ferron.database.jdbc;

/** Per-writer feedback. The transaction size and the number of pending PDI rows never change. */
final class AdaptiveBatchSize {
    private final BatchLatency latency;
    private static final int LATENCY_STREAK = 3;
    private static final int PRESSURE_STREAK = 2;
    private static final int SETTLING_SENDS = 4;
    private int slow, pressure, settling;
    final AdaptiveStrategy strategy;
    private int maximum;
    private int fast;
    private int current;

    AdaptiveBatchSize(int maximum) {
        this(maximum, AdaptiveStrategy.BALANCED);
    }

    AdaptiveBatchSize(int maximum, AdaptiveStrategy strategy) {
        this.strategy = strategy;
        latency = strategy.latency ? new BatchLatency() : null;
        this.maximum = current = maximum;
    }

    void limit(int cap) {
        maximum = Math.min(maximum, cap);
        resize(Math.min(current, maximum));
    }

    int size() { return current; }
    int maximum() { return maximum; }

    void record(long elapsedNs) {
        if (strategy.memory) {
            Runtime vm = Runtime.getRuntime();
            observe(elapsedNs, vm.totalMemory() - vm.freeMemory(), vm.maxMemory());
        } else {
            observe(elapsedNs, 0, 0);
        }
    }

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
        pressure = strategy.memory && usedHeap >= maxHeap - maxHeap / 10 ? pressure + 1 : 0;
        if (pressure >= PRESSURE_STREAK) {
            shrink();
            return;
        }
        if (settling > 0) {
            settling--;
            return;
        }
        if (latency != null && !latency.ready(elapsedNs, current)) return;
        slow = latency != null && latency.slow(elapsedNs, current) ? slow + 1 : 0;
        if (latency != null && slow == 0 && pressure == 0 && current == maximum) {
            latency.learn(elapsedNs, current);
        }
        fast = current < maximum && (latency == null || latency.recovered(elapsedNs, current))
                && (!strategy.memory || usedHeap < maxHeap - maxHeap / 4)
                ? fast + 1 : 0;
        if (slow >= LATENCY_STREAK) shrink();
        else if (fast >= LATENCY_STREAK) resize((int)Math.min(maximum, 2L * current));
    }
}
