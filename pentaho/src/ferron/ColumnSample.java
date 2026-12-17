package ferron;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Temporary data for the dialog. Only the schema goes into the KTR. */
final class ColumnSample {
    final JsonArray rows;
    final JsonObject options;
    final Map<String, Integer> lengths = new LinkedHashMap<>();
    final Set<String> removed;
    private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]*)");
    private static final Pattern DECIMAL = Pattern.compile("-?(0|[1-9][0-9]*)\\.[0-9]+");
    private static final Pattern TEXT = Pattern.compile("(?i).*(phone|tel[eé]fono|mobile|postal|zip|c[oó]digo).*");

    static ColumnSample read(Path worker, Path csv, JsonObject config, boolean fresh, Consumer<Process> started) throws Exception {
        if (!Files.isRegularFile(csv)) throw new IOException("No se encontró el archivo CSV.");
        FerronInputMeta input = new FerronInputMeta();
        input.config = config.toString();
        JsonObject request = input.options();
        for (JsonElement c : columns(request)) {
            JsonObject field = c.getAsJsonObject();
            ColumnParser.prepare(field, ColumnParser.from(field));
        }
        Process process = new ProcessBuilder(worker.toString(), csv.toString(), "--sample-v1")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            started.accept(process);
            try (Writer out = new OutputStreamWriter(process.getOutputStream(), UTF_8)) {
                out.write(request.toString());
                out.write('\n');
            }
            try (Reader in = new InputStreamReader(process.getInputStream(), UTF_8)) {
                JsonObject message = JsonParser.parseReader(in).getAsJsonObject();
                if (message.has("error")) throw new IOException(message.get("error").getAsString());
                if (process.waitFor() != 0 || !message.has("sample")) throw new IOException("Revisa la versión de ferron-worker.");
                return new ColumnSample(config, message.getAsJsonObject("sample"), fresh);
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static JsonArray columns(JsonObject options) {
        return options.getAsJsonObject("schema").getAsJsonArray("columns");
    }

    ColumnSample(JsonObject config, JsonObject sample, boolean fresh) {
        options = config.deepCopy();
        rows = sample.getAsJsonArray("rows");
        JsonObject schema = options.getAsJsonObject("schema");
        JsonArray previous = columns(options);
        boolean initial = fresh && schema.equals(JsonParser.parseString(new FerronInputMeta().config).getAsJsonObject().get("schema"));
        Map<String, JsonObject> old = new LinkedHashMap<>();
        if (!initial) for (JsonElement e : previous) {
            JsonObject column = e.getAsJsonObject();
            old.put(column.get("propertyName").getAsString(), column);
        }
        JsonArray header = sample.get("headers").isJsonNull() ? null : sample.getAsJsonArray("headers");
        int width = header != null ? header.size() : rows.size() == 0 ? 0 : rows.get(0).getAsJsonArray().size();
        if (width == 0) throw new IllegalArgumentException("El archivo no contiene columnas.");
        for (JsonElement row : rows) if (row.getAsJsonArray().size() != width)
            throw new IllegalArgumentException("La muestra contiene filas de distinto ancho.");
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        names.addAll(Arrays.asList(FerronInputMeta.DIAGNOSTICS));
        JsonArray fields = new JsonArray();
        for (int i = 0; i < width; i++) {
            String name = header != null ? header.get(i).getAsString()
                    : !initial && i < previous.size() ? previous.get(i).getAsJsonObject().get("propertyName").getAsString()
                    : "column_" + (i + 1);
            if (name.trim().isEmpty() || !names.add(name))
                throw new IllegalArgumentException("Encabezado vacío, duplicado o reservado en la columna " + (i + 1));
            JsonObject saved = old.remove(name);
            JsonObject detected = infer(name, i);
            fields.add(saved == null ? detected : saved);
        }
        removed = old.keySet();
        if (options.has("rules")) for (JsonElement rule : options.getAsJsonArray("rules")) {
            String name = rule.getAsJsonObject().getAsJsonObject("condition").get("field").getAsString();
            if (!lengths.containsKey(name)) throw new IllegalArgumentException("El CSV no contiene el campo de regla " + name);
        }
        schema.add("columns", fields);
        syncKeys(options);
    }

    static void syncKeys(JsonObject options) {
        JsonObject schema = options.getAsJsonObject("schema");
        Set<String> marked = new LinkedHashSet<>();
        for (JsonElement e : columns(options)) {
            JsonObject c = e.getAsJsonObject();
            if (c.get("isPrimaryKey").getAsBoolean()) marked.add(c.get("propertyName").getAsString());
        }
        JsonArray keys = new JsonArray();
        if (schema.has("primaryKeys")) for (JsonElement e : schema.getAsJsonArray("primaryKeys"))
            if (marked.remove(e.getAsString())) keys.add(e);
        for (String name : marked) keys.add(name);
        schema.add("primaryKeys", keys);
    }

    private JsonObject infer(String name, int index) {
        int max = 0;
        boolean nullable = rows.size() == 0;
        String type = null;
        for (JsonElement r : rows) {
            String value = r.getAsJsonArray().get(index).getAsString();
            max = Math.max(max, value.codePointCount(0, value.length()));
            if (value.isEmpty()) { nullable = true; continue; }
            if ("string".equals(type)) continue;
            String next = classify(value);
            if (type == null) type = next;
            else if (!type.equals(next)) type = (numeric(type) && numeric(next)) ? "float" : "string";
        }
        lengths.put(name, max);
        if (type == null || TEXT.matcher(name).matches() || (nullable && (numeric(type) || "boolean".equals(type)))) type = "string";
        JsonObject field = new JsonObject();
        field.addProperty("propertyName", name);
        if (DateColumn.FORMATS.contains(type)) {
            field.addProperty("format", type);
            type = "date";
        }
        field.addProperty("dataType", type);
        field.addProperty("nullable", nullable);
        field.addProperty("isPrimaryKey", false);
        field.addProperty("isGenerated", false);
        field.addProperty("updatable", true);
        return field;
    }

    private static boolean numeric(String type) { return "integer".equals(type) || "float".equals(type); }

    private static String classify(String text) {
        if ("true".equals(text) || "false".equals(text)) return "boolean";
        if (text.length() > 64) return "string";
        try {
            if (INTEGER.matcher(text).matches()) {
                long value = Long.parseLong(text);
                if (value >= -9007199254740991L && value <= 9007199254740991L) return "integer";
            }
            if (DECIMAL.matcher(text).matches() && Double.isFinite(Double.parseDouble(text))) return "float";
            if ((text.length() == 10 || text.length() == 19) && text.charAt(4) == '-' && text.charAt(7) == '-') {
                LocalDate.parse(text.substring(0, 10));
                if (text.length() == 10) return "yyyy-MM-dd";
                if (text.charAt(13) != ':' || text.charAt(16) != ':') return "string";
                if (text.charAt(10) == 'T' || text.charAt(10) == ' ') {
                    LocalTime.parse(text.substring(11));
                    return text.charAt(10) == 'T' ? "yyyy-MM-dd'T'HH:mm:ss" : "yyyy-MM-dd HH:mm:ss";
                }
            }
        } catch (NumberFormatException | DateTimeException ignored) { /* Preserve ambiguous values. */ }
        return "string";
    }
}