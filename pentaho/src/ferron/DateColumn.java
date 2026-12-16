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
        if (value == null || value.isJsonNull() || value.getAsString().isEmpty()) {
            if (nullable) return null;
            throw new DateTimeException("Missing date");
        }
        String text = value.getAsString();
        if (!withTime) {
            return Date.from(LocalDate.parse(text, parser).atStartOfDay(zone).toInstant());
        }
        LocalDateTime local = LocalDateTime.parse(text, parser);
        // A daylight-saving gap must not silently change the supplied time.
        ZonedDateTime zoned = local.atZone(zone);
        if (!zoned.toLocalDateTime().equals(local)) throw new DateTimeException("Invalid local time");
        return Date.from(zoned.toInstant());
    }
}
