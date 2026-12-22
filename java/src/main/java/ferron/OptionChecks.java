package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Additional v1 checks for the typed API. Legacy calls retain worker-side validation. */
final class OptionChecks {
    private OptionChecks() {}

    static void rules(BatchSchema schema, JsonArray rules) {
        Set<String> fields = new HashSet<>();
        for (BatchColumn column : schema.columns()) fields.add(column.propertyName());
        Set<String> ids = new HashSet<>();
        for (JsonElement item : rules) {
            JsonObject rule = JsonFields.object(item, "rule");
            JsonFields.only(rule, "id", "condition", "action");
            if (!ids.add(JsonFields.name(rule, "id"))) throw new IllegalArgumentException("Duplicate rule id");
            JsonFields.choice(rule, "action", BatchOptions.Action.class);
            JsonObject condition = JsonFields.object(rule.get("condition"), "condition");
            if (!fields.contains(JsonFields.name(condition, "field"))) throw JsonFields.invalid("rule field");
            switch (JsonFields.name(condition, "operator")) {
                case "equals": case "notEquals": case "startsWith": case "endsWith": case "contains":
                    JsonFields.only(condition, "field", "operator", "value");
                    JsonFields.string(condition.get("value"), "value");
                    break;
                case "in": case "notIn":
                    JsonFields.only(condition, "field", "operator", "values");
                    JsonArray values = JsonFields.array(condition, "values");
                    if (values.size() == 0) throw JsonFields.invalid("values");
                    for (JsonElement value : values) JsonFields.string(value, "values");
                    break;
                case "exists": case "notExists": case "isEmpty": case "isNotEmpty":
                    JsonFields.only(condition, "field", "operator");
                    break;
                default: throw JsonFields.invalid("operator");
            }
        }
    }

    static void csv(JsonObject csv) {
        JsonFields.only(csv, "delimiter", "quote", "escape", "doubleQuote", "hasHeaders",
                "encoding", "trim", "errorPolicy", "chunkSize", "maxColumns",
                "maxFieldBytes", "maxRecordBytes", "maxChunkBytes");
        // Optional CSV values deserialize as None when explicitly null.
        csv.entrySet().removeIf(entry -> entry.getValue().isJsonNull());
        for (String flag : new String[]{"doubleQuote", "hasHeaders"}) if (csv.has(flag)) JsonFields.bool(csv, flag);
        allowed(csv, "encoding", "Utf8", "Windows1252", "Utf16Le", "Utf16Be", "Auto");
        allowed(csv, "trim", "None", "Headers", "Fields", "All");
        allowed(csv, "errorPolicy", "FailFast", "ContinueOnError");
        char delimiter = character(csv, "delimiter", ',');
        char quote = character(csv, "quote", '"');
        char escape = character(csv, "escape", 0);
        if (delimiter == quote || escape == delimiter || escape == quote) throw JsonFields.invalid("CSV characters");
        limit(csv, "chunkSize", 1000);
        limit(csv, "maxColumns", 1024);
        long field = limit(csv, "maxFieldBytes", 1L << 20);
        long record = limit(csv, "maxRecordBytes", 8L << 20);
        long chunk = limit(csv, "maxChunkBytes", 16L << 20);
        if (field > record || record > chunk) throw JsonFields.invalid("CSV byte limits");
    }

    private static long limit(JsonObject csv, String key, long fallback) {
        if (!csv.has(key)) return fallback;
        long value = JsonFields.count(csv, key);
        if (value == 0) throw JsonFields.invalid(key);
        csv.addProperty(key, value);
        return value;
    }

    private static char character(JsonObject csv, String key, int fallback) {
        if (!csv.has(key)) return (char) fallback;
        String value = JsonFields.string(csv.get(key), key);
        if (value.length() != 1 || value.charAt(0) > 127 || "\0\n\r".contains(value)) throw JsonFields.invalid(key);
        return value.charAt(0);
    }

    private static void allowed(JsonObject csv, String key, String... choices) {
        if (csv.has(key) && !Arrays.asList(choices).contains(JsonFields.name(csv, key))) throw JsonFields.invalid(key);
    }
}
