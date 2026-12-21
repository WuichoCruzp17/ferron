package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, UTF_8));
        return () -> readMessage(reader);
    }

    static JsonObject configuration(JsonObject options) {
        JsonObject config = options.deepCopy();
        config.addProperty("version", 1);
        if (!config.has("concurrency")) config.addProperty("concurrency", 1);
        if (!"1".equals(config.get("concurrency").toString())) {
            throw new IllegalArgumentException("Java requires concurrency = 1");
        }
        if (!config.has("errorPolicy")) config.addProperty("errorPolicy", "FAIL_FAST");
        if (!config.has("rules")) config.add("rules", new JsonArray());
        return config;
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
        java.util.Objects.requireNonNull(dispatcher);
        JsonObject config = configuration(options);

        ProcessBuilder builder = new ProcessBuilder(worker.toAbsolutePath().toString(), csv.toString());
        if (positionalFlag != null) builder.command().add(positionalFlag);
        if (profile) builder.command().add("--profile");
        Process process = builder.redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (java.io.InputStream stream = process.getInputStream();
             BufferedWriter output = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), UTF_8))) {
            started.accept(process);
            Responses input = decoder.open(stream);
            String[] columns = null;
            JsonObject request = config;
            while (true) {
                output.write(request.toString());
                output.write('\n');
                output.flush();
                JsonObject response = input.next();
                if (positionalFlag != null && columns == null) {
                    columns = readColumns(response, config);
                    response = input.next();
                }
                if (response.has("report")) {
                    if (process.waitFor() != 0) throw new IOException("Ferron exited unsuccessfully");
                    return response.getAsJsonObject("report");
                }
                JsonObject work = response.getAsJsonObject("work");
                request = complete(new Chunk(work.get("chunkId").getAsString(),
                        work.get("sequence").getAsLong(), work.get("action").getAsString(),
                        directRows ? work.getAsJsonArray("rows") :
                        columns == null ? work.getAsJsonArray("items") : unpack(work, columns)), dispatcher);
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static JsonObject readMessage(BufferedReader input) throws IOException {
        String line = input.readLine();
        if (line == null) throw new IOException("Ferron stopped before sending a report");
        JsonObject response = JsonParser.parseString(line).getAsJsonObject();
        if (response.has("error")) throw new IOException(response.get("error").getAsString());
        return response;
    }

    private static String[] readColumns(JsonObject header, JsonObject config) throws IOException {
        JsonArray fields = header.getAsJsonArray("positionalV1");
        JsonArray expected = config.getAsJsonObject("schema").getAsJsonArray("columns");
        if (fields == null || fields.size() != expected.size()) {
            throw new IOException("Expected positional-v1 schema from Ferron worker");
        }
        String[] names = new String[fields.size()];
        for (int i = 0; i < fields.size(); i++) {
            JsonArray field = fields.get(i).getAsJsonArray();
            JsonObject column = expected.get(i).getAsJsonObject();
            if (field.size() != 2 || !field.get(0).equals(column.get("propertyName"))
                    || !field.get(1).equals(column.get("dataType"))) {
                throw new IOException("Unexpected positional column at index " + i);
            }
            names[i] = field.get(0).getAsString();
        }
        return names;
    }

    private static JsonArray unpack(JsonObject work, String[] columns) throws IOException {
        JsonArray items = new JsonArray();
        for (JsonElement element : work.getAsJsonArray("rows")) {
            JsonArray row = element.getAsJsonArray();
            if (row.size() != 7 || row.get(5).getAsJsonArray().size() != columns.length) {
                throw new IOException("Invalid positional row width");
            }
            JsonArray values = row.get(5).getAsJsonArray();
            JsonArray missing = row.get(6).getAsJsonArray();
            JsonObject payload = new JsonObject();
            int next = 0;
            for (int i = 0; i < columns.length; i++) {
                if (next < missing.size() && missing.get(next).getAsInt() == i) {
                    if (!values.get(i).isJsonNull()) throw new IOException("Expected missing value");
                    next++;
                } else {
                    payload.add(columns[i], values.get(i));
                }
            }
            if (next != missing.size()) throw new IOException("Invalid missing column indices");
            JsonObject item = new JsonObject();
            item.add("recordIndex", row.get(0));
            item.add("sourceLine", row.get(1));
            item.add("sourcePosition", row.get(2));
            item.add("recordIdentifier", row.get(3));
            item.add("action", work.get("action"));
            item.add("ruleId", row.get(4));
            item.add("payload", payload);
            items.add(item);
        }
        return items;
    }

    static JsonObject complete(Chunk chunk, Dispatcher dispatcher) throws InterruptedException {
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
