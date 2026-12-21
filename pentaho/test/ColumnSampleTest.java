package ferron;

import com.google.gson.*;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class ColumnSampleTest {
    private static ColumnSample load(Path worker, Path file, JsonObject config) throws Exception {
        return ColumnSample.read(worker, file, config, true, p -> {});
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path worker = Paths.get(args[0]);
        Path csv = Paths.get(args[1], "fields.csv");
        JsonObject defaults = JsonParser.parseString(new FerronInputMeta().config).getAsJsonObject();
        check(defaults.get("chunkSize").getAsInt() == 800, "New step batch size");
        FerronInputMeta meta = new FerronInputMeta();
        JsonObject saved = defaults.deepCopy();
        saved.remove("chunkSize");
        meta.config = saved.toString();
        check(meta.options().get("chunkSize").getAsInt() == 800, "Missing batch size");
        saved.addProperty("chunkSize", 650);
        meta.config = saved.toString();
        check(meta.options().get("chunkSize").getAsInt() == 650, "Preserve explicit batch size");
        JsonObject config = defaults.deepCopy();
        config.add("csvOptions", JsonParser.parseString("{\"delimiter\":\";\"}"));
        String header = "id;name;Phone 1;amount;active;code;date;optional\n";
        String row = "1;\"A;B\";123456789;2.75;true;001;2024-02-29;\n";
        StringBuilder data = new StringBuilder(header);
        for (int i = 0; i < 201; i++) data.append(row);
        Files.write(csv, data.toString().getBytes(UTF_8));
        ColumnSample sample = load(worker, csv, config);
        check(sample.rows.size() == 200 && sample.lengths.get("name") == 3, "Sample and quoting");
        JsonArray columns = ColumnSample.columns(sample.options);
        String[] types = {"integer","string","string","float","boolean","string","date","string"};
        for (int i = 0; i < types.length; i++) {
            check(types[i].equals(columns.get(i).getAsJsonObject().get("dataType").getAsString()), "Type " + i);
        }
        check(columns.get(7).getAsJsonObject().get("nullable").getAsBoolean(), "Nullable");
        check(sample.options.getAsJsonObject("schema").getAsJsonArray("primaryKeys").size() == 0, "No guessed key");
        columns.get(0).getAsJsonObject().addProperty("isPrimaryKey", true);
        columns.get(0).getAsJsonObject().addProperty("dataType", "string");
        ColumnSample.syncKeys(sample.options);
        sample.options.add("rules", JsonParser.parseString("[{\"id\":\"r\",\"condition\":{\"field\":\"active\","
                + "\"operator\":\"equals\",\"value\":\"false\"},\"action\":\"REJECT\"}]"));
        ColumnSample again = load(worker, csv, sample.options);
        check(again.options.equals(sample.options), "Reload changed schema or rules");
        Files.write(csv, "id;name\n1;A\n".getBytes(UTF_8));
        try {
            load(worker, csv, sample.options);
            throw new AssertionError("Lost rule");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("active"), "Missing rule field");
        }
        Files.write(csv, "id;ID\n1;2\n".getBytes(UTF_8));
        try {
            load(worker, csv, config);
            throw new AssertionError("Duplicate names");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("duplicado"), "Header collision");
        }
        config.getAsJsonObject("csvOptions").addProperty("hasHeaders", false);
        Files.write(csv, row.getBytes(UTF_8));
        ColumnSample unnamed = load(worker, csv, config);
        check(unnamed.rows.size() == 1 && unnamed.lengths.containsKey("column_8"), "Headerless CSV");
        if (args.length > 2) {
            ColumnSample customers = load(worker, Paths.get(args[2]), defaults);
            check(customers.rows.size() == 200 && customers.lengths.size() == 12, "Customer fixture");
            for (JsonElement field : ColumnSample.columns(customers.options)) {
                JsonObject c = field.getAsJsonObject();
                System.out.println(c.get("propertyName") + " " + c.get("dataType") + " " + c.get("format"));
            }
        }
        System.out.println("CSV column discovery passed");
    }
}