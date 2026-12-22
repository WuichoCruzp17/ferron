package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.Objects;

/** Immutable version 1 job settings. Paths and credentials belong to the caller. */
public final class BatchOptions {
    public enum Action { INSERT, UPDATE, UPSERT, API, REJECT }
    public enum ErrorPolicy { FAIL_FAST, CONTINUE_ON_ERROR }
    public enum ReportMode { FULL, METRICS }

    private final JsonObject data;
    private final BatchSchema schema;

    private BatchOptions(JsonObject input) {
        JsonFields.only(input, "version", "schema", "rules", "defaultAction", "chunkSize",
                "concurrency", "errorPolicy", "reportMode", "csvOptions");
        if (input.has("version") && JsonFields.count(input, "version") != 1) throw JsonFields.invalid("version");
        data = BatchConfiguration.prepare(input);
        schema = BatchSchema.fromJson(JsonFields.object(data.get("schema"), "schema"));
        long size = JsonFields.count(data, "chunkSize");
        if (size == 0 || size > Integer.MAX_VALUE) throw JsonFields.invalid("chunkSize");
        data.addProperty("chunkSize", (int) size);
        data.addProperty("concurrency", 1);
        if (!data.has("reportMode")) data.addProperty("reportMode", "full");
        defaultAction();
        errorPolicy();
        reportMode();
        OptionChecks.rules(schema, JsonFields.array(data, "rules"));
        if (data.has("csvOptions")) OptionChecks.csv(JsonFields.object(data.get("csvOptions"), "csvOptions"));
    }

    public static Builder builder(BatchSchema schema) { return new Builder(schema); }
    public static BatchOptions fromJson(JsonObject input) { return new BatchOptions(input); }
    public BatchSchema schema() { return schema; }
    public int chunkSize() { return data.get("chunkSize").getAsInt(); }
    public Action defaultAction() { return JsonFields.choice(data, "defaultAction", Action.class); }
    public ErrorPolicy errorPolicy() { return JsonFields.choice(data, "errorPolicy", ErrorPolicy.class); }
    public ReportMode reportMode() {
        String mode = JsonFields.name(data, "reportMode");
        if ("full".equals(mode)) return ReportMode.FULL;
        if ("metrics".equals(mode)) return ReportMode.METRICS;
        throw JsonFields.invalid("reportMode");
    }
    public JsonObject toJson() { return data.deepCopy(); }

    public static final class Builder {
        private final JsonObject data = new JsonObject();

        private Builder(BatchSchema schema) { data.add("schema", schema.toJson()); }
        public Builder defaultAction(Action action) { data.addProperty("defaultAction", action.name()); return this; }
        public Builder chunkSize(int size) { data.addProperty("chunkSize", size); return this; }
        public Builder errorPolicy(ErrorPolicy policy) { data.addProperty("errorPolicy", policy.name()); return this; }
        public Builder reportMode(ReportMode mode) {
            data.addProperty("reportMode", mode.name().toLowerCase(Locale.ROOT));
            return this;
        }
        public Builder rules(JsonArray rules) { data.add("rules", Objects.requireNonNull(rules).deepCopy()); return this; }
        public Builder csvOptions(JsonObject csv) { data.add("csvOptions", Objects.requireNonNull(csv).deepCopy()); return this; }
        public BatchOptions build() { return fromJson(data); }
    }
}
