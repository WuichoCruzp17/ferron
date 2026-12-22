package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Arrays;

/** Strict field checks without Gson's string and number coercions. */
final class JsonFields {
    private JsonFields() {}

    static void only(JsonObject data, String... fields) {
        if (!Arrays.asList(fields).containsAll(data.keySet())) {
            throw new IllegalArgumentException("Unexpected configuration field");
        }
    }

    static JsonObject object(JsonElement value, String field) {
        if (value == null || !value.isJsonObject()) throw invalid(field);
        return value.getAsJsonObject();
    }

    static JsonArray array(JsonObject data, String field) {
        JsonElement value = data.get(field);
        if (value == null || !value.isJsonArray()) throw invalid(field);
        return value.getAsJsonArray();
    }

    static String string(JsonElement value, String field) {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw invalid(field);
        return value.getAsString();
    }

    static String name(JsonObject data, String field) {
        String value = string(data.get(field), field);
        if (value.trim().isEmpty()) throw invalid(field);
        return value;
    }

    static String optionalText(JsonObject data, String field) {
        return !data.has(field) || data.get(field).isJsonNull() ? null : string(data.get(field), field);
    }

    static void bool(JsonObject data, String field) {
        JsonElement value = data.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw invalid(field);
    }

    static long count(JsonObject data, String field) {
        JsonElement value = data.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw invalid(field);
        String number = value.getAsString();
        try {
            long n = Long.parseLong(number);
            if (n >= 0 && Long.toString(n).equals(number)) return n;
        } catch (NumberFormatException ignored) {
            // Do not echo potentially sensitive values in validation errors.
        }
        throw invalid(field);
    }

    static <T extends Enum<T>> T choice(JsonObject data, String field, Class<T> type) {
        String value = name(data, field);
        for (T constant : type.getEnumConstants()) if (constant.name().equals(value)) return constant;
        throw invalid(field);
    }

    static IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException("Missing or invalid " + field);
    }
}
