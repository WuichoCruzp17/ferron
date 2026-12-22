package ferron;

import com.google.gson.JsonObject;
import java.util.Locale;
import java.util.Objects;

/** Immutable column definition. Names and custom type identifiers are case sensitive. */
public final class BatchColumn {
    public enum Type { INTEGER, STRING, BOOLEAN, FLOAT, DATE, JSON, VECTOR, CUSTOM }

    private final JsonObject data;

    private BatchColumn(JsonObject data) {
        this.data = data;
    }

    public static Builder builder(String name, Type type) {
        if (type == Type.CUSTOM) throw new IllegalArgumentException("Use custom() for a named custom type");
        return custom(name, Objects.requireNonNull(type).name().toLowerCase(Locale.ROOT));
    }

    public static Builder custom(String name, String dataType) {
        return new Builder(Objects.requireNonNull(name), Objects.requireNonNull(dataType));
    }

    public String propertyName() { return data.get("propertyName").getAsString(); }
    public String columnName() { return JsonFields.optionalText(data, "columnName"); }
    public String dataType() { return data.get("dataType").getAsString(); }
    public Type type() {
        for (Type type : Type.values()) {
            if (type.name().toLowerCase(Locale.ROOT).equals(dataType())) return type;
        }
        return Type.CUSTOM;
    }
    public boolean nullable() { return data.get("nullable").getAsBoolean(); }
    public boolean isPrimaryKey() { return data.get("isPrimaryKey").getAsBoolean(); }
    public boolean isGenerated() { return data.get("isGenerated").getAsBoolean(); }
    public boolean updatable() { return data.get("updatable").getAsBoolean(); }
    public JsonObject toJson() { return data.deepCopy(); }

    public static BatchColumn fromJson(JsonObject source) {
        JsonObject copy = Objects.requireNonNull(source).deepCopy();
        JsonFields.only(copy, "propertyName", "columnName", "dataType", "nullable",
                "isPrimaryKey", "isGenerated", "updatable");
        JsonFields.name(copy, "propertyName");
        JsonFields.name(copy, "dataType");
        if (JsonFields.optionalText(copy, "columnName") != null) JsonFields.name(copy, "columnName");
        for (String field : new String[]{"nullable", "isPrimaryKey", "isGenerated", "updatable"}) {
            JsonFields.bool(copy, field);
        }
        return new BatchColumn(copy);
    }

    public static final class Builder {
        private final JsonObject data = new JsonObject();
        private Builder(String name, String type) {
            data.addProperty("propertyName", name);
            data.addProperty("dataType", type);
            nullable(false);
            primaryKey(false);
            generated(false);
            updatable(false);
        }
        public Builder columnName(String value) { data.addProperty("columnName", Objects.requireNonNull(value)); return this; }
        public Builder nullable(boolean value) { data.addProperty("nullable", value); return this; }
        public Builder primaryKey(boolean value) { data.addProperty("isPrimaryKey", value); return this; }
        public Builder generated(boolean value) { data.addProperty("isGenerated", value); return this; }
        public Builder updatable(boolean value) { data.addProperty("updatable", value); return this; }
        public BatchColumn build() { return fromJson(data); }
    }
}
