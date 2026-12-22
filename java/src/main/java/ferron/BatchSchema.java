package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Ordered columns. Imported composite key order is independent of CSV column order. */
public final class BatchSchema {
    private final JsonObject data;
    private final List<BatchColumn> columns;
    private final List<String> keys;

    private BatchSchema(JsonObject copy) {
        data = copy;
        JsonFields.only(data, "entityName", "columns", "primaryKeys", "tableName", "schema");
        JsonFields.name(data, "entityName");
        for (String field : new String[]{"tableName", "schema"}) {
            if (JsonFields.optionalText(data, field) != null) JsonFields.name(data, field);
        }
        Set<String> names = new HashSet<>();
        Set<String> marked = new HashSet<>();
        List<BatchColumn> ordered = new ArrayList<>();
        for (JsonElement entry : JsonFields.array(data, "columns")) {
            BatchColumn column = BatchColumn.fromJson(JsonFields.object(entry, "column"));
            if (!names.add(column.propertyName())) throw new IllegalArgumentException("Duplicate propertyName");
            if (column.isPrimaryKey()) marked.add(column.propertyName());
            ordered.add(column);
        }
        List<String> primary = new ArrayList<>();
        for (JsonElement key : JsonFields.array(data, "primaryKeys")) {
            String name = JsonFields.string(key, "primaryKeys");
            if (!marked.remove(name)) throw new IllegalArgumentException("Unexpected or duplicate primary key");
            primary.add(name);
        }
        if (primary.isEmpty() || !marked.isEmpty()) {
            throw new IllegalArgumentException("primaryKeys must match the marked columns");
        }
        columns = Collections.unmodifiableList(ordered);
        keys = Collections.unmodifiableList(primary);
    }

    public static Builder builder(String entityName) { return new Builder(entityName); }
    public static BatchSchema fromJson(JsonObject data) { return new BatchSchema(data.deepCopy()); }
    public String entityName() { return data.get("entityName").getAsString(); }
    public String tableName() { return JsonFields.optionalText(data, "tableName"); }
    public String schema() { return JsonFields.optionalText(data, "schema"); }
    public List<BatchColumn> columns() { return columns; }
    public List<String> primaryKeys() { return keys; }
    public JsonObject toJson() { return data.deepCopy(); }

    public static final class Builder {
        private final JsonObject data = new JsonObject();
        private final JsonArray columns = new JsonArray();
        private final JsonArray keys = new JsonArray();

        private Builder(String name) {
            data.addProperty("entityName", Objects.requireNonNull(name));
            data.add("columns", columns);
            data.add("primaryKeys", keys);
        }
        public Builder column(BatchColumn column) {
            columns.add(column.toJson());
            if (column.isPrimaryKey()) keys.add(column.propertyName());
            return this;
        }
        public Builder tableName(String name) { data.addProperty("tableName", Objects.requireNonNull(name)); return this; }
        public Builder schema(String name) { data.addProperty("schema", Objects.requireNonNull(name)); return this; }
        public BatchSchema build() { return fromJson(data); }
    }
}
