package ferron.pentaho.output;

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
      description="Insert mapped rows in JDBC batches", image="output.svg",
      isSeparateClassLoaderNeeded=false)
public final class FerronOutputMeta extends TableOutputMeta {
    @Override public void setDefault() {
        super.setDefault();
        mode = Mode.AUTO;
        setTableName("");
        setCommitSize(800);
        setSpecifyFields(true);
        setUseBatchUpdate(true);
        setFieldStream(new String[0]);
        setFieldDatabase(new String[0]);
    }

    private static final String KEY = "ferron_write_mode";
    Mode mode = Mode.AUTO;

    private static Mode parse(String value) throws KettleXMLException {
        if (value == null || value.isEmpty()) return Mode.BATCH;
        try { return Mode.valueOf(value); }
        catch (IllegalArgumentException invalid) { throw new KettleXMLException("Invalid Ferron write mode"); }
    }

    @Override public String getXML() {
        return super.getXML() + XMLHandler.addTagValue(KEY, mode.name());
    }

    @Override public void loadXML(Node node, List<DatabaseMeta> db, IMetaStore store) throws KettleXMLException {
        super.loadXML(node, db, store);
        mode = parse(XMLHandler.getTagValue(node, KEY));
    }

    @Override public void saveRep(Repository repo, IMetaStore store, ObjectId trans, ObjectId step)
            throws KettleException {
        super.saveRep(repo, store, trans, step);
        repo.saveStepAttribute(trans, step, KEY, mode.name());
    }

    @Override public void readRep(Repository repo, IMetaStore store, ObjectId step, List<DatabaseMeta> db)
            throws KettleException {
        super.readRep(repo, store, step, db);
        mode = parse(repo.getStepAttributeString(step, KEY));
    }

    @Override public String getDialogClassName() { return FerronOutputDialog.class.getName(); }

    @Override public StepInterface getStep(StepMeta step, StepDataInterface data, int copy,
                                           TransMeta meta, Trans trans) {
        return new FerronOutput(step, data, copy, meta, trans);
    }
}
