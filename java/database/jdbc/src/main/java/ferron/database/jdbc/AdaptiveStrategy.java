package ferron.database.jdbc;

/** Feedback sources used for successful full JDBC sends. */
public enum AdaptiveStrategy {
    OFF(false, false), MEMORY(true, false), LATENCY(false, true), BALANCED(true, true);

    final boolean memory;
    final boolean latency;

    AdaptiveStrategy(boolean memory, boolean latency) {
        this.memory = memory;
        this.latency = latency;
    }
}
