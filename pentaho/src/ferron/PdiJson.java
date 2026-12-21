package ferron;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import java.io.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Consume one positional-v1 message per acknowledgement without buffering an entire JSON line. */
final class PdiJson {
    static Ferron.Responses open(InputStream stream) {
        JsonReader reader = new JsonReader(new BufferedReader(new InputStreamReader(stream, UTF_8)));
        // The worker sends multiple top-level objects on the same pipe.
        reader.setStrictness(Strictness.LENIENT);
        return () -> {
            reader.beginObject();
            String key = reader.nextName();
            JsonObject response = new JsonObject();
            response.add(key, "work".equals(key) ? work(reader) : JsonParser.parseReader(reader));
            reader.endObject();
            if ("error".equals(key)) throw new IOException(response.get(key).getAsString());
            return response;
        };
    }

    private static JsonObject work(JsonReader reader) throws IOException {
        JsonObject work = new JsonObject();
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            if (!"rows".equals(key)) {
                work.add(key, JsonParser.parseReader(reader));
                continue;
            }
            JsonArray rows = new JsonArray();
            reader.beginArray();
            while (reader.hasNext()) {
                // Preserve the seven positions used by the shared dispatch loop.
                reader.beginArray();
                JsonArray row = new JsonArray(7);
                reader.skipValue(); // record index
                row.add(JsonNull.INSTANCE);
                row.add(reader.nextLong()); // source line
                reader.skipValue(); // source position
                row.add(JsonNull.INSTANCE);
                reader.skipValue(); // record identifier
                row.add(JsonNull.INSTANCE);
                row.add(JsonParser.parseReader(reader)); // rule id
                row.add(JsonParser.parseReader(reader)); // typed payload
                reader.skipValue(); // missing indices map to null in PDI
                row.add(JsonNull.INSTANCE);
                reader.endArray();
                rows.add(row);
            }
            reader.endArray();
            work.add(key, rows);
        }
        reader.endObject();
        return work;
    }

    private PdiJson() {}
}
