package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;

/** Column names belong to one worker session. Direct PDI rows stay positional. */
final class BatchRows {
    private final boolean positional;
    private final boolean direct;
    private String[] columns;

    BatchRows(boolean positional, boolean direct) {
        this.positional = positional;
        this.direct = direct;
    }

    void readHeader(Ferron.Responses input, JsonObject config) throws IOException {
        if (positional) columns = readColumns(input.next(), config);
    }

    Ferron.Chunk decode(JsonObject work) throws IOException {
        JsonArray items = direct ? work.getAsJsonArray("rows")
                : positional ? unpack(work, columns) : work.getAsJsonArray("items");
        return new Ferron.Chunk(work.get("chunkId").getAsString(), work.get("sequence").getAsLong(),
                work.get("action").getAsString(), items);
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
}
