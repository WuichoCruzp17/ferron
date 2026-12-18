package ferron.pentaho.output;

import ferron.database.core.*;
import java.util.*;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.core.row.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;

public final class FerronOutput extends BaseStep implements StepInterface {
    private final List<Object[]> pending = new ArrayList<>();
    private PdiWriteSession session;
    private WritePlan plan;
    private int size;
    private int[] indexes;
    private ValueMetaInterface[] fields;

    FerronOutput(StepMeta step, StepDataInterface data, int copy, TransMeta meta, Trans trans) {
        super(step, data, copy, meta, trans);
    }

    private void begin(FerronOutputMeta m) throws KettleException {
        if (m.getDatabaseMeta() == null || m.truncateTable() || m.isTableNameInField())
            throw new KettleException("Select a fixed INSERT destination");
        size = Integer.parseInt(environmentSubstitute(m.getCommitSize()));
        String schema = environmentSubstitute(m.getSchemaName());
        String table = environmentSubstitute(m.getTableName());
        String[] source = m.getFieldStream(), target = m.getFieldDatabase();
        if (source == null || target == null || source.length != target.length || source.length == 0)
            throw new KettleException("Map at least one field");
        indexes = new int[source.length];
        fields = new ValueMetaInterface[source.length];
        List<WritePlan.Column> columns = new ArrayList<>();
        for (int i = 0; i < source.length; i++) {
            indexes[i] = getInputRowMeta().indexOfValue(source[i]);
            if (indexes[i] < 0) throw new KettleException("Missing input field " + source[i]);
            fields[i] = getInputRowMeta().getValueMeta(indexes[i]);
            columns.add(new WritePlan.Column(i, target[i]));
        }
        session = PdiWriteSession.openMapped(getTrans(), this, getPartitionID(),
                m.getDatabaseMeta().getName(), size, schema, table, target);
        plan = new WritePlan(schema == null || schema.isEmpty() ? null : schema,
                table, columns, session.transaction());
        logBasic("Ferron INSERT requested=" + m.mode + " selected=" + session.select(plan, m.mode));
    }

    private void flush() throws KettleException {
        if (pending.isEmpty()) return;
        try {
            new WriteExecutor(session).execute(plan, pending, this::isStopped);
            for (int i = 0; i < pending.size(); i++) incrementLinesOutput();
            pending.clear();
        } catch (WriteFailure failure) {
            throw new KettleException("Ferron INSERT failed (" + failure.reason + "). Check destination before retry.");
        }
    }

    @Override public boolean processRow(StepMetaInterface meta, StepDataInterface data) throws KettleException {
        Object[] row = getRow();
        if (row == null) {
            if (!isStopped()) flush();
            if (session != null) session.close();
            setOutputDone();
            return false;
        }
        if (session == null) begin((FerronOutputMeta) meta);
        Object[] values = new Object[indexes.length];
        for (int i = 0; i < indexes.length; i++)
            values[i] = fields[i].convertToNormalStorageType(row[indexes[i]]);
        pending.add(values);
        if (pending.size() >= size) flush();
        return true;
    }

    @Override public void dispose(StepMetaInterface meta, StepDataInterface data) {
        pending.clear();
        try {
            if (session != null) session.close();
        } catch (KettleException error) {
            logError("Cannot close Ferron connection");
            setErrors(1);
        } finally {
            super.dispose(meta, data);
        }
    }
}
