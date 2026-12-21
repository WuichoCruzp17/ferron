package ferron.pentaho.output;

import ferron.database.jdbc.AdaptiveStrategy;
import ferron.database.jdbc.KeySql;
import ferron.database.jdbc.KeySql.Operation;

import org.pentaho.di.core.annotations.Step;
import ferron.database.jdbc.WriteSelection.Mode;
import java.util.List;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.exception.*;
import org.pentaho.di.core.xml.XMLHandler;
import org.pentaho.di.repository.*;
import org.pentaho.metastore.api.IMetaStore;
import org.w3c.dom.Node;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.trans.steps.tableoutput.TableOutputMeta;

// Reuse PDI's connection references, field mappings and KTR/repository codecs.
@Step(id="FerronOutput", name="Ferron Database Output",
      categoryDescription="i18n:org.pentaho.di.trans.step:BaseStep.Category.Output",
      description="Write mapped rows in JDBC batches", image="output.svg",
      isSeparateClassLoaderNeeded=false)
public final class FerronOutputMeta extends TableOutputMeta {
    @Override public void setDefault() {
        super.setDefault();
        cache = TableMetadataCache.NEW;
        lengths = LengthSettings.OFF;
        operation = Operation.INSERT;
        keys = "";
        mode = Mode.AUTO;
        binaryCopy = doubleBuffer = false;
        adaptiveStrategy = AdaptiveStrategy.OFF;
        bufferKiB = 256;
        commitRows = "";
        setTableName("");
        setCommitSize(800);
        setTruncateTable(false);
        setSpecifyFields(true);
        setUseBatchUpdate(true);
        setFieldStream(new String[0]);
        setFieldDatabase(new String[0]);
    }

    private static final String OP = "ferron_operation", KEYS = "ferron_key_columns";
    LengthSettings lengths = LengthSettings.OFF;
    TableMetadataCache cache = TableMetadataCache.OFF;
    Operation operation = Operation.INSERT;
    String keys = "";

    private void readOperation(String op, String fields) throws KettleXMLException {
        try { operation = op == null || op.isEmpty() ? Operation.INSERT : Operation.valueOf(op); }
        catch (IllegalArgumentException e) { throw new KettleXMLException("Invalid Ferron operation"); }
        keys = fields == null ? "" : fields;
    }

    private static final String KEY = "ferron_write_mode";
    Mode mode = Mode.AUTO;
    private static final String COMMIT = "ferron_stream_commit";
    String commitRows = "";

    private static final String BUFFER = "ferron_stream_buffer_kib";
    int bufferKiB = 256;
    private static final String BINARY = "ferron_binary_copy";
    private static final String DOUBLE = "ferron_double_buffer";
    private static final String ADAPTIVE = "ferron_adaptive_batches";
    private static final String STRATEGY = "ferron_adaptive_strategy";
    boolean binaryCopy, doubleBuffer;
    AdaptiveStrategy adaptiveStrategy = AdaptiveStrategy.OFF;

    private static AdaptiveStrategy strategy(String value, boolean legacy) throws KettleXMLException {
        if (value == null || value.trim().isEmpty())
            return legacy ? AdaptiveStrategy.BALANCED : AdaptiveStrategy.OFF;
        try { return AdaptiveStrategy.valueOf(value.trim()); }
        catch (IllegalArgumentException invalid) { throw new KettleXMLException("Invalid adaptive JDBC strategy"); }
    }

    private static int buffer(String value) throws KettleXMLException {
        if (value == null || value.trim().isEmpty()) return 256;
        if (!value.trim().matches("256|512|1024|2048|4096"))
            throw new KettleXMLException("Invalid stream buffer size in KiB");
        return Integer.parseInt(value.trim());
    }

    private static Mode parse(String value) throws KettleXMLException {
        if (value == null || value.isEmpty()) return Mode.BATCH;
        try { return Mode.valueOf(value); }
        catch (IllegalArgumentException invalid) { throw new KettleXMLException("Invalid Ferron write mode"); }
    }

    @Override public String getXML() {
        return super.getXML() + cache.xml() + lengths.xml() + XMLHandler.addTagValue(OP, operation.name()) + XMLHandler.addTagValue(KEYS, keys)
                + XMLHandler.addTagValue(KEY, mode.name()) + XMLHandler.addTagValue(COMMIT, commitRows)
                + XMLHandler.addTagValue(BUFFER, Integer.toString(bufferKiB))
                + XMLHandler.addTagValue(BINARY, binaryCopy) + XMLHandler.addTagValue(DOUBLE, doubleBuffer)
                + XMLHandler.addTagValue(ADAPTIVE, adaptiveStrategy != AdaptiveStrategy.OFF)
                + XMLHandler.addTagValue(STRATEGY, adaptiveStrategy.name());
    }

    @Override public void loadXML(Node node, List<DatabaseMeta> db, IMetaStore store) throws KettleXMLException {
        super.loadXML(node, db, store);
        lengths = LengthSettings.read(XMLHandler.getSubNode(node, LengthSettings.TAG));
        cache = TableMetadataCache.read(XMLHandler.getSubNode(node, TableMetadataCache.TAG));
        readOperation(XMLHandler.getTagValue(node, OP), XMLHandler.getTagValue(node, KEYS));
        binaryCopy = "Y".equalsIgnoreCase(XMLHandler.getTagValue(node, BINARY));
        adaptiveStrategy = strategy(XMLHandler.getTagValue(node, STRATEGY),
                "Y".equalsIgnoreCase(XMLHandler.getTagValue(node, ADAPTIVE)));
        doubleBuffer = "Y".equalsIgnoreCase(XMLHandler.getTagValue(node, DOUBLE));
        bufferKiB = buffer(XMLHandler.getTagValue(node, BUFFER));
        commitRows = java.util.Objects.toString(XMLHandler.getTagValue(node, COMMIT), "").trim();
        mode = parse(XMLHandler.getTagValue(node, KEY));
    }

    @Override public void saveRep(Repository repo, IMetaStore store, ObjectId trans, ObjectId step)
            throws KettleException {
        super.saveRep(repo, store, trans, step);
        repo.saveStepAttribute(trans, step, LengthSettings.TAG, lengths.xml());
        repo.saveStepAttribute(trans, step, TableMetadataCache.TAG, cache.xml());
        repo.saveStepAttribute(trans, step, OP, operation.name());
        repo.saveStepAttribute(trans, step, KEYS, keys);
        repo.saveStepAttribute(trans, step, BINARY, binaryCopy);
        repo.saveStepAttribute(trans, step, DOUBLE, doubleBuffer);
        repo.saveStepAttribute(trans, step, ADAPTIVE, adaptiveStrategy != AdaptiveStrategy.OFF);
        repo.saveStepAttribute(trans, step, STRATEGY, adaptiveStrategy.name());
        repo.saveStepAttribute(trans, step, BUFFER, Integer.toString(bufferKiB));
        repo.saveStepAttribute(trans, step, COMMIT, commitRows);
        repo.saveStepAttribute(trans, step, KEY, mode.name());
    }

    @Override public void readRep(Repository repo, IMetaStore store, ObjectId step, List<DatabaseMeta> db)
            throws KettleException {
        super.readRep(repo, store, step, db);
        lengths = LengthSettings.repository(repo.getStepAttributeString(step, LengthSettings.TAG));
        cache = TableMetadataCache.repository(repo.getStepAttributeString(step, TableMetadataCache.TAG));
        readOperation(repo.getStepAttributeString(step, OP), repo.getStepAttributeString(step, KEYS));
        binaryCopy = repo.getStepAttributeBoolean(step, BINARY);
        adaptiveStrategy = strategy(repo.getStepAttributeString(step, STRATEGY),
                repo.getStepAttributeBoolean(step, ADAPTIVE));
        doubleBuffer = repo.getStepAttributeBoolean(step, DOUBLE);
        bufferKiB = buffer(repo.getStepAttributeString(step, BUFFER));
        commitRows = java.util.Objects.toString(repo.getStepAttributeString(step, COMMIT), "").trim();
        mode = parse(repo.getStepAttributeString(step, KEY));
    }

    @Override public boolean supportsErrorHandling() { return true; }

    @Override public String getDialogClassName() { return FerronOutputDialog.class.getName(); }

    @Override public StepInterface getStep(StepMeta step, StepDataInterface data, int copy,
                                           TransMeta meta, Trans trans) {
        return new FerronOutput(step, data, copy, meta, trans);
    }
}
