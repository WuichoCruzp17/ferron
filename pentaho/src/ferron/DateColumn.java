package ferron;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.time.*;
import java.time.format.*;
import java.time.temporal.ChronoField;
import java.util.*;

/** Pentaho-only date conversion. The worker still reads the original string. */
final class DateColumn {
    static final List<String> FORMATS = Arrays.asList(
            "yyyy/MM/dd HH:mm:ss.SSS",
            "yyyy/MM/dd HH:mm:ss.SSS XXX",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy/MM/dd HH:mm:ss XXX",
            "yyyyMMddHHmmss",
            "yyyy/MM/dd",
            "yyyy-MM-dd",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss XXX",
            "yyyyMMdd",
            "MM/dd/yyyy",
            "MM/dd/yyyy HH:mm:ss",
            "MM-dd-yyyy",
            "MM-dd-yyyy HH:mm:ss",
            "MM/dd/yy",
            "MM-dd-yy",
            "dd/MM/yyyy",
            "dd-MM-yyyy",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss");

    // One bounded cache per step column. Never share a mutable Date between rows.
    private static final int SLOT_BITS = 11;
    private static final int SLOTS = 1 << SLOT_BITS;
    private static final int PROBES = 8;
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
        // Mix the high bits too. Similar dates often differ in just one digit.
        int home = (text.hashCode() * 0x9e3779b9) >>> (32 - SLOT_BITS);
        int target = home;
        for (int offset = 0; offset < PROBES; offset++) {
            int slot = (home + offset) & (SLOTS - 1);
            if (keys[slot] == null) {
                target = slot;
                break;
            }
            if (text.equals(keys[slot])) return new Date(millis[slot]);
        }
        // Evict only after strict parsing succeeds. A full window replaces its home slot.
        long value = parseMillis(text);
        millis[target] = value;
        keys[target] = text;
        return new Date(value);
    }

    private long parseMillis(String text) {
        if (!withTime) {
            return LocalDate.parse(text, parser).atStartOfDay(zone).toInstant().toEpochMilli();
        }
        if (pattern.endsWith("XXX")) return OffsetDateTime.parse(text, parser).toInstant().toEpochMilli();
        LocalDateTime local = LocalDateTime.parse(text, parser);
        if (pattern.endsWith("'Z'")) return local.toInstant(ZoneOffset.UTC).toEpochMilli();
        // A daylight-saving gap must not silently change the supplied time.
        ZonedDateTime zoned = local.atZone(zone);
        if (!zoned.toLocalDateTime().equals(local)) throw new DateTimeException("Invalid local time");
        return zoned.toInstant().toEpochMilli();
    }
}
