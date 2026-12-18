package ferron.pentaho.output;

import org.pentaho.di.core.annotations.Step;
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
        setTableName("");
        setCommitSize(800);
        setSpecifyFields(true);
        setUseBatchUpdate(true);
        setFieldStream(new String[0]);
        setFieldDatabase(new String[0]);
    }

    @Override public String getDialogClassName() { return FerronOutputDialog.class.getName(); }

    @Override public StepInterface getStep(StepMeta step, StepDataInterface data, int copy,
                                           TransMeta meta, Trans trans) {
        return new FerronOutput(step, data, copy, meta, trans);
    }
}
