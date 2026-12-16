package ferron;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.*;
import java.time.format.*;
import java.time.temporal.ChronoField;
import java.util.*;

/** Pentaho-only date conversion. The worker still reads the original string. */
final class DateColumn {
    private static final List<String> FORMATS = Arrays.asList(
            "yyyy-MM-dd", "dd/MM/yyyy", "MM/dd/yyyy",
            "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss");

    // One bounded cache per step column. Never share a mutable Date between rows.
    private static final int SLOTS = 2048;
    private String[] keys;
    private long[] millis;
    private final DateTimeFormatter parser;
    private final ZoneId zone = ZoneId.systemDefault();
    private final boolean withTime;
    private final boolean nullable;
    final String pattern;

    static DateColumn from(JsonObject column) {
        if (!column.has("format")) return null;
        JsonElement format = column.get("format");
        if (!"date".equals(column.get("dataType").getAsString()) ||
                !format.isJsonPrimitive() || !format.getAsJsonPrimitive().isString() ||
                !FORMATS.contains(format.getAsString())) {
            throw new IllegalArgumentException("Formato no válido para " +
                    column.get("propertyName").getAsString() + ". Usa dataType date y uno de " + FORMATS);
        }
        return new DateColumn(format.getAsString(), column.get("nullable").getAsBoolean());
    }

    private DateColumn(String pattern, boolean nullable) {
        this.pattern = pattern;
        this.nullable = nullable;
        withTime = pattern.contains("HH");
        parser = new DateTimeFormatterBuilder().appendPattern(pattern)
                .parseDefaulting(ChronoField.ERA, 1)
                .toFormatter(Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    }

    Date parse(JsonElement value) {
        return parseText(value == null || value.isJsonNull() ? null : value.getAsString());
    }

    Date parseText(String text) {
        if (text == null || text.isEmpty()) {
            if (nullable) return null;
            throw new DateTimeException("Missing date");
        }
        if (keys == null) {
            keys = new String[SLOTS];
            millis = new long[SLOTS];
        }
        int hash = text.hashCode();
        int slot = (hash ^ (hash >>> 16)) & (SLOTS - 1);
        if (!text.equals(keys[slot])) {
            // Update the key only after strict parsing succeeds.
            millis[slot] = parseMillis(text);
            keys[slot] = text;
        }
        return new Date(millis[slot]);
    }

    private long parseMillis(String text) {
        if (!withTime) {
            return LocalDate.parse(text, parser).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        LocalDateTime local = LocalDateTime.parse(text, parser);
        // A daylight-saving gap must not silently change the supplied time.
        ZonedDateTime zoned = local.atZone(zone);
        if (!zoned.toLocalDateTime().equals(local)) throw new DateTimeException("Invalid local time");
        return zoned.toInstant().toEpochMilli();
    }
}
