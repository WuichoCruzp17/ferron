package ferron;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BatchOptionsTest {
    private static final BatchColumn ID = BatchColumn.builder("id", BatchColumn.Type.INTEGER)
            .primaryKey(true).build();

    private static BatchOptions.Builder options() {
        return BatchOptions.builder(BatchSchema.builder("Customer").column(ID).build())
                .defaultAction(BatchOptions.Action.API).chunkSize(100);
    }

    @Test void defaultsMatchTheLegacyContract() {
        BatchOptions job = options().build();
        assertEquals(BatchOptions.ErrorPolicy.FAIL_FAST, job.errorPolicy());
        assertEquals(BatchOptions.ReportMode.FULL, job.reportMode());
        assertEquals(1, job.toJson().get("version").getAsInt());
        assertEquals(1, job.toJson().get("concurrency").getAsInt());
        assertEquals(0, job.toJson().getAsJsonArray("rules").size());
        assertEquals(BatchColumn.Type.INTEGER, job.schema().columns().get(0).type());
    }

    @Test void orderedSchemaAndCompositeKeysRoundTripIndependently() {
        BatchSchema schema = BatchSchema.builder("Customer").column(ID)
                .column(BatchColumn.custom("tenant", "tenant_code").primaryKey(true).build()).build();
        JsonObject data = schema.toJson();
        JsonArray keys = data.getAsJsonArray("primaryKeys");
        keys.add(keys.remove(0));
        BatchSchema imported = BatchSchema.fromJson(data);
        assertEquals("tenant", imported.primaryKeys().get(0));
        assertEquals("id", imported.columns().get(0).propertyName());
        assertEquals(BatchColumn.Type.CUSTOM, imported.columns().get(1).type());
        assertEquals(data, imported.toJson());
        assertThrows(UnsupportedOperationException.class, () -> imported.columns().clear());
        assertThrows(UnsupportedOperationException.class, () -> imported.primaryKeys().clear());
    }

    @Test void mutableInputsAndExportsCannotModifyBuiltOptions() {
        JsonArray rules = JsonParser.parseString("[{\"id\":\"a\",\"condition\":{\"field\":\"id\","
                + "\"operator\":\"equals\",\"value\":\"2\"},\"action\":\"REJECT\"}]").getAsJsonArray();
        JsonObject csv = new JsonObject();
        csv.addProperty("delimiter", ";");
        BatchOptions.Builder builder = options().rules(rules).csvOptions(csv);
        rules.remove(0);
        csv.addProperty("delimiter", ",");
        BatchOptions job = builder.build();
        builder.chunkSize(1);
        JsonObject json = job.toJson();
        BatchOptions copy = BatchOptions.fromJson(json);
        json.getAsJsonObject("schema").getAsJsonArray("columns").remove(0);
        assertEquals(job.toJson(), copy.toJson());
        assertEquals(100, job.chunkSize());
        assertEquals(1, job.toJson().getAsJsonArray("rules").size());
        assertEquals(";", job.toJson().getAsJsonObject("csvOptions").get("delimiter").getAsString());
    }

    @Test void rejectsInvalidSizesAndVersionWithoutCoercion() {
        for (String value : new String[]{"0", "-1", "1.5", "2147483648", "\"1\"", "true", "null"}) {
            JsonObject data = options().build().toJson();
            data.add("chunkSize", JsonParser.parseString(value));
            assertThrows(IllegalArgumentException.class, () -> BatchOptions.fromJson(data));
        }
        for (String key : new String[]{"version", "concurrency"}) {
            JsonObject data = options().build().toJson();
            data.addProperty(key, 2);
            assertThrows(IllegalArgumentException.class, () -> BatchOptions.fromJson(data));
        }
    }

    @Test void invalidSchemaAndMissingFieldsFailDuringConstruction() {
        assertThrows(IllegalArgumentException.class, () -> BatchSchema.builder("Customer").build());
        assertThrows(IllegalArgumentException.class, () -> BatchSchema.builder("Customer").column(ID).column(ID).build());
        JsonObject schema = options().build().schema().toJson();
        schema.getAsJsonArray("primaryKeys").add("unknown");
        assertThrows(IllegalArgumentException.class, () -> BatchSchema.fromJson(schema));
        for (String key : new String[]{"defaultAction", "schema", "chunkSize"}) {
            JsonObject data = options().build().toJson();
            data.remove(key);
            assertThrows(IllegalArgumentException.class, () -> BatchOptions.fromJson(data));
            data.add(key, JsonNull.INSTANCE);
            assertThrows(IllegalArgumentException.class, () -> BatchOptions.fromJson(data));
        }
        JsonObject column = ID.toJson();
        column.addProperty("nullable", "false");
        assertThrows(IllegalArgumentException.class, () -> BatchColumn.fromJson(column));
    }

    @Test void invalidRuleReferencesAndCsvLimitsFailBeforeLaunch() {
        JsonArray rules = JsonParser.parseString("[{\"id\":\"a\",\"condition\":{\"field\":\"bad\","
                + "\"operator\":\"exists\"},\"action\":\"REJECT\"}]").getAsJsonArray();
        assertThrows(IllegalArgumentException.class, () -> options().rules(rules).build());
        for (String csv : new String[]{"{\"delimiter\":\"\\n\"}", "{\"escape\":\",\"}",
                "{\"chunkSize\":0}", "{\"maxRecordBytes\":1}", "{\"unknown\":true}"}) {
            JsonObject value = JsonParser.parseString(csv).getAsJsonObject();
            assertThrows(IllegalArgumentException.class, () -> options().csvOptions(value).build());
        }
    }
}
