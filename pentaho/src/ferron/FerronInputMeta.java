package ferron;

import com.google.gson.*;
import java.util.*;
import org.pentaho.di.core.annotations.Step;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.exception.*;
import org.pentaho.di.core.row.*;
import org.pentaho.di.core.row.value.ValueMetaFactory;
import org.pentaho.di.core.variables.VariableSpace;
import org.pentaho.di.core.xml.XMLHandler;
import org.pentaho.di.repository.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.metastore.api.IMetaStore;
import org.w3c.dom.Node;

// Spoon 8.3 resolves the dialog through the cached plugin-directory loader.
@Step(id = "FerronInput", name = "Ferron CSV Input", categoryDescription = "i18n:org.pentaho.di.trans.step:BaseStep.Category.Input",
    description = "Read and validate CSV batches with Ferron", image = "ferron.svg", isSeparateClassLoaderNeeded = false)
public class FerronInputMeta extends BaseStepMeta implements StepMetaInterface {
    String csv;
    String config;
    boolean strict;
    boolean binary;
    // Missing values preserve the global defaults used by legacy steps.
    Boolean prefetch;
    Boolean profile;

    private static Boolean setting(String text) {
        if (text == null || text.isEmpty()) return null;
        return "Y".equalsIgnoreCase(text) || Boolean.parseBoolean(text);
    }

    boolean prefetchEnabled() {
        return prefetch != null ? prefetch : Boolean.getBoolean("FERRON_PREFETCH");
    }

    boolean profileEnabled(VariableSpace variables) {
        return profile != null ? profile : Boolean.parseBoolean(variables.getVariable(
                "FERRON_PROFILE", System.getProperty("FERRON_PROFILE", "false")));
    }

    static final int DEFAULT_CHUNK_SIZE = 800;

    public FerronInputMeta() {
        setDefault();
    }

    @Override public void setDefault() {
        csv = "";
        config = "{\n  \"schema\": {\n    \"entityName\": \"Customer\", \"primaryKeys\": [\"id\"],\n"
            + "    \"columns\": [{\"propertyName\":\"id\", \"dataType\":\"integer\", \"nullable\":false,\n"
            + "      \"isPrimaryKey\":true, \"isGenerated\":false, \"updatable\":false}]\n"
            + "  },\n  \"rules\": [], \"defaultAction\": \"API\", \"chunkSize\": " + DEFAULT_CHUNK_SIZE + "\n}";
        binary = false;
        strict = false;
        prefetch = profile = null;
    }

    @Override public StepIOMetaInterface getStepIOMeta() {
        return new StepIOMeta(false, true, false, false, false, false);
    }

    @Override public String getDialogClassName() { return "ferron.FerronInputDialog"; }
    @Override public StepDataInterface getStepData() { return new BaseStepData() {}; }
    @Override public StepInterface getStep(StepMeta meta, StepDataInterface data, int copy, TransMeta tm, Trans trans) {
        return new FerronInput(meta, data, copy, tm, trans);
    }

    @Override public String getXML() {
        return XMLHandler.addTagValue("csv_path", csv) + XMLHandler.addTagValue("config_json", config)
            + XMLHandler.addTagValue("fail_on_reject", strict)
            + XMLHandler.addTagValue("binary", binary)
            + (prefetch == null ? "" : XMLHandler.addTagValue("prefetch", prefetch.booleanValue()))
            + (profile == null ? "" : XMLHandler.addTagValue("profile", profile.booleanValue()));
    }

    @Override public void loadXML(Node node, List<DatabaseMeta> db, IMetaStore store) {
        csv = XMLHandler.getTagValue(node, "csv_path");
        config = XMLHandler.getTagValue(node, "config_json");
        strict = "Y".equalsIgnoreCase(XMLHandler.getTagValue(node, "fail_on_reject"));
        binary = Boolean.TRUE.equals(setting(XMLHandler.getTagValue(node, "binary")));
        prefetch = setting(XMLHandler.getTagValue(node, "prefetch"));
        profile = setting(XMLHandler.getTagValue(node, "profile"));
    }

    @Override public void saveRep(Repository rep, IMetaStore store, ObjectId trans, ObjectId step) throws KettleException {
        rep.saveStepAttribute(trans, step, "csv_path", csv);
        rep.saveStepAttribute(trans, step, "config_json", config);
        rep.saveStepAttribute(trans, step, "fail_on_reject", strict);
        rep.saveStepAttribute(trans, step, "binary", binary ? "Y" : "N");
        if (prefetch != null) rep.saveStepAttribute(trans, step, "prefetch", prefetch ? "Y" : "N");
        if (profile != null) rep.saveStepAttribute(trans, step, "profile", profile ? "Y" : "N");
    }

    @Override public void readRep(Repository rep, IMetaStore store, ObjectId step, List<DatabaseMeta> db) throws KettleException {
        csv = rep.getStepAttributeString(step, "csv_path");
        config = rep.getStepAttributeString(step, "config_json");
        strict = rep.getStepAttributeBoolean(step, "fail_on_reject");
        binary = Boolean.TRUE.equals(setting(rep.getStepAttributeString(step, "binary")));
        prefetch = setting(rep.getStepAttributeString(step, "prefetch"));
        profile = setting(rep.getStepAttributeString(step, "profile"));
    }

    JsonObject options() {
        JsonObject result = JsonParser.parseString(config).getAsJsonObject();
        if (result.has("version") && !"1".equals(result.get("version").toString()))
            throw new IllegalArgumentException("Expected Ferron configuration version 1");
        if (!result.has("chunkSize")) result.addProperty("chunkSize", DEFAULT_CHUNK_SIZE);
        if (!result.has("defaultAction")) result.addProperty("defaultAction", "API");
        if (!result.get("chunkSize").toString().matches("[1-9][0-9]*"))
            throw new IllegalArgumentException("chunkSize must be a positive integer");
        result.addProperty("reportMode", "metrics");
        result.addProperty("errorPolicy", "FAIL_FAST");
        return Ferron.configuration(result);
    }

    static final String[] DIAGNOSTICS = {"_ferron_chunk_id", "_ferron_sequence", "_ferron_action",
        "_ferron_source_line", "_ferron_rule_id"};

    static RowMetaInterface layout(JsonObject options, String origin) throws KettleStepException {
        RowMeta row = new RowMeta();
        try {
            JsonArray columns = options.getAsJsonObject("schema").getAsJsonArray("columns");
            if (columns.size() == 0) throw new IllegalArgumentException("Empty schema");
            Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            names.addAll(Arrays.asList(DIAGNOSTICS));
            for (JsonElement entry : columns) {
                JsonObject column = entry.getAsJsonObject();
                String name = column.get("propertyName").getAsString();
                if (name.trim().isEmpty() || !names.add(name))
                    throw new IllegalArgumentException("Empty, duplicate or reserved column: " + name);
                ColumnParser parser = ColumnParser.from(column);
                int type;
                switch (column.get("dataType").getAsString()) {
                    case "integer": type = ValueMetaInterface.TYPE_INTEGER; break;
                    case "BigNumber": type = ValueMetaInterface.TYPE_BIGNUMBER; break;
                    case "Number": case "float": type = ValueMetaInterface.TYPE_NUMBER; break;
                    case "boolean": type = ValueMetaInterface.TYPE_BOOLEAN; break;
                    case "date": type = parser == null ? ValueMetaInterface.TYPE_STRING : ValueMetaInterface.TYPE_DATE; break;
                    case "json": case "vector": case "string":
                        type = ValueMetaInterface.TYPE_STRING; break;
                    default: throw new IllegalArgumentException("Unsupported dataType for " + name);
                }
                ValueMetaInterface field = ValueMetaFactory.createValueMeta(name, type);
                if (parser != null && parser.pattern != null) field.setConversionMask(parser.pattern);
                if (parser instanceof NumberColumn) {
                    field.setDecimalSymbol(".");
                    field.setGroupingSymbol(",");
                    field.setCurrencySymbol("$");
                }
                row.addValueMeta(field);
            }
            for (int i = 0; i < DIAGNOSTICS.length; i++) {
                int type = (i == 1 || i == 3) ? ValueMetaInterface.TYPE_INTEGER : ValueMetaInterface.TYPE_STRING;
                row.addValueMeta(ValueMetaFactory.createValueMeta(DIAGNOSTICS[i], type));
            }
            for (ValueMetaInterface field : row.getValueMetaList()) field.setOrigin(origin);
            return row;
        } catch (Exception error) {
            throw new KettleStepException("Invalid Ferron schema: " + error.getMessage(), error);
        }
    }

    @Override public void getFields(RowMetaInterface row, String name, RowMetaInterface[] info, StepMeta next,
            VariableSpace space, Repository rep, IMetaStore store) throws KettleStepException {
        try {
            RowMetaInterface fields = layout(options(), name);
            row.clear();
            row.addRowMeta(fields);
        } catch (RuntimeException e) {
            throw new KettleStepException("Invalid Ferron configuration", e);
        }
    }
}
