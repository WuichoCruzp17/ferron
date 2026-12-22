package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;

public final class Ferron {
    private Ferron() {}

    public enum Format { OBJECTS, POSITIONAL_V1 }

    public static final class Chunk {
        private final String chunkId;
        private final long sequence;
        private final String action;
        private final JsonArray items;

        public Chunk(String chunkId, long sequence, String action, JsonArray items) {
            this.chunkId = chunkId;
            this.sequence = sequence;
            this.action = action;
            this.items = items;
        }

        public String chunkId() { return chunkId; }
        public long sequence() { return sequence; }
        public String action() { return action; }
        public JsonArray items() { return items; }
    }

    @FunctionalInterface
    public interface Dispatcher {
        long dispatch(Chunk chunk) throws Exception;
    }

    /** Execute an immutable version 1 job using object-based JSON Lines. */
    public static BatchResult execute(Path worker, Path csv, BatchOptions options, Dispatcher dispatcher)
            throws IOException, InterruptedException {
        return execute(worker, csv, options, Format.OBJECTS, dispatcher);
    }

    /** Execute a typed job with the same synchronous dispatcher as executeBatch. */
    public static BatchResult execute(Path worker, Path csv, BatchOptions options, Format format,
                                      Dispatcher dispatcher) throws IOException, InterruptedException {
        JsonObject report = executeBatch(worker, csv, options.toJson(), format, dispatcher);
        try {
            return new BatchResult(report);
        } catch (IllegalArgumentException invalidReport) {
            throw new IOException("Invalid Ferron execution report", invalidReport);
        }
    }

    public static JsonObject executeBatch(Path worker, Path csv, JsonObject options,
                                          Dispatcher dispatcher) throws IOException, InterruptedException {
        return executeBatch(worker, csv, options, Format.OBJECTS, dispatcher);
    }

    public static JsonObject executeBatch(Path worker, Path csv, JsonObject options, Format format,
                                          Dispatcher dispatcher) throws IOException, InterruptedException {
        java.util.Objects.requireNonNull(format);
        String flag = format == Format.POSITIONAL_V1 ? "--positional-v1" : null;
        return run(worker, csv, options, flag, dispatcher, Ferron::jsonLines);
    }

    interface Responses {
        JsonObject next() throws IOException;
    }

    interface Decoder {
        Responses open(java.io.InputStream stream) throws IOException;
    }

    static Responses jsonLines(java.io.InputStream stream) {
        return JsonLines.open(stream);
    }

    static JsonObject configuration(JsonObject options) {
        return BatchConfiguration.prepare(options);
    }

    static JsonObject complete(Chunk chunk, Dispatcher dispatcher) throws InterruptedException {
        return Acknowledgement.complete(chunk, dispatcher);
    }

    static JsonObject run(Path worker, Path csv, JsonObject options, String positionalFlag,
                          Dispatcher dispatcher, Decoder decoder) throws IOException, InterruptedException {
        return run(worker, csv, options, positionalFlag, dispatcher, decoder, process -> {}, false, false);
    }

    // Package-private hook for the PDI step to stop a worker blocked reading the CSV.
    static JsonObject executeTrackedRows(Path worker, Path csv, JsonObject options, Dispatcher dispatcher,
                                     java.util.function.Consumer<Process> started, Decoder decoder, boolean prefetch, boolean profile)
            throws IOException, InterruptedException {
        String flag = prefetch ? "--positional-v1-prefetch" : "--positional-v1";
        return run(worker, csv, options, flag, dispatcher, decoder, started, true, profile);
    }

    static JsonObject run(Path worker, Path csv, JsonObject options, String positionalFlag,
                                  Dispatcher dispatcher, Decoder decoder, java.util.function.Consumer<Process> started,
                                  boolean directRows, boolean profile)
            throws IOException, InterruptedException {
        return BatchSession.execute(options, dispatcher, new BatchRows(positionalFlag != null, directRows),
                () -> LocalWorker.open(worker, csv, positionalFlag, profile, started, decoder));
    }
}
