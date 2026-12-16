package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.file.Path;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Ferron {
    private Ferron() {}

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

    public static JsonObject executeBatch(Path worker, Path csv, JsonObject options,
                                          Dispatcher dispatcher) throws IOException, InterruptedException {
        java.util.Objects.requireNonNull(dispatcher);
        JsonObject config = options.deepCopy();
        config.addProperty("version", 1);
        if (!config.has("concurrency")) config.addProperty("concurrency", 1);
        if (!"1".equals(config.get("concurrency").toString())) {
            throw new IllegalArgumentException("Java requires concurrency = 1");
        }
        if (!config.has("errorPolicy")) config.addProperty("errorPolicy", "FAIL_FAST");
        if (!config.has("rules")) config.add("rules", new JsonArray());

        Process process = new ProcessBuilder(worker.toAbsolutePath().toString(), csv.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (BufferedReader input = new BufferedReader(new InputStreamReader(process.getInputStream(), UTF_8));
             BufferedWriter output = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), UTF_8))) {
            JsonObject request = config;
            while (true) {
                output.write(request.toString());
                output.write('\n');
                output.flush();
                String line = input.readLine();
                if (line == null) throw new IOException("Ferron stopped before sending a report");
                JsonObject response = JsonParser.parseString(line).getAsJsonObject();
                if (response.has("error")) throw new IOException(response.get("error").getAsString());
                if (response.has("report")) {
                    if (process.waitFor() != 0) throw new IOException("Ferron exited unsuccessfully");
                    return response.getAsJsonObject("report");
                }
                JsonObject work = response.getAsJsonObject("work");
                request = complete(new Chunk(work.get("chunkId").getAsString(),
                        work.get("sequence").getAsLong(), work.get("action").getAsString(),
                        work.getAsJsonArray("items")), dispatcher);
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static JsonObject complete(Chunk chunk, Dispatcher dispatcher) throws InterruptedException {
        JsonObject reply = new JsonObject();
        reply.addProperty("chunkId", chunk.chunkId());
        reply.addProperty("started", true);
        try {
            long count = dispatcher.dispatch(chunk);
            if (count < 0) throw new IllegalArgumentException("Negative dispatcher count");
            reply.addProperty("succeeded", true);
            reply.addProperty("API".equals(chunk.action()) ? "resultCount" : "affectedRows", count);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception failure) {
            reply.addProperty("succeeded", false);
            JsonObject error = new JsonObject();
            error.addProperty("code", "JAVA_DISPATCH_ERROR");
            error.addProperty("message", failure.toString());
            reply.add("error", error);
        }
        return reply;
    }
}
