package ferron;

import com.google.gson.*;
import java.util.*;

final class StringColumn extends ColumnParser {
    private static final String ZEROS = "0000000000000";
    static final List<String> FORMATS = Arrays.asList(ZEROS, "#############", "UPPER", "LOWER");

    StringColumn(JsonObject field) { super(mask(field)); }

    private static String mask(JsonObject field) {
        JsonElement value = field.get("format");
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || !FORMATS.contains(value.getAsString()))
            throw new IllegalArgumentException("Invalid string format for " + field.get("propertyName"));
        return value.getAsString();
    }

    @Override String parseText(String text) {
        if (text == null || text.isEmpty()) return text;
        switch (pattern) {
            case "UPPER": return text.toUpperCase(Locale.ROOT);
            case "LOWER": return text.toLowerCase(Locale.ROOT);
            case ZEROS:
                int length = text.codePointCount(0, text.length());
                return length >= ZEROS.length() ? text : ZEROS.substring(length) + text;
            default: return text; // Optional positions preserve leading zeros and never truncate.
        }
    }
}
