package ferron.pentaho.output;

import ferron.database.jdbc.BatchProfile;
import ferron.database.jdbc.AdaptiveStrategy;
import ferron.database.jdbc.KeySql;
import ferron.database.jdbc.KeySql.Operation;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.util.*;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.core.row.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;

public final class FerronOutput extends BaseStep implements StepInterface {
    private List<Object[]> pending = new ArrayList<>();
    private JdbcRows jdbcRows;
    private LengthValidator lengths;
    private int copyOffset = -1;
    private BatchProfile profile;
    private InputQueueProfile inputProfile;
    private final java.util.function.BooleanSupplier stopped = this::isStopped;
    private final java.util.function.BooleanSupplier cancelWait = () -> isStopped() || getTrans().getErrors() != 0;
    private PdiWriteSession session;
    private WritePlan plan;
    private WriteExecutor executor;
    private String catalog;
    private StreamingWrite.Stream stream;
    private OutputRate rate;
    private Operation operation;
    private int size;
    private int[] indexes;
    private ValueMetaInterface[] fields;
    private int[] direct, decode;

    FerronOutput(StepMeta step, StepDataInterface data, int copy, TransMeta meta, Trans trans) {
        super(step, data, copy, meta, trans);
    }

    private void begin(FerronOutputMeta m) throws KettleException {
        if (m.getDatabaseMeta() == null || m.isTableNameInField())
            throw new KettleException("Select a fixed destination");
        if (m.truncateTable() && (getStepMeta().getCopies() != 1 || getStepMeta().isPartitioned()
                || getStepMeta().isClustered() || getTrans().isPreview()))
            throw new KettleException("Truncate table requires one local step copy outside preview");
        rate = new OutputRate(getVariable("FERRON_OUTPUT_ROWS_PER_SECOND"),
                getVariable("FERRON_OUTPUT_BYTES_PER_SECOND"));
        size = Integer.parseInt(environmentSubstitute(m.getCommitSize()));
        String schema = environmentSubstitute(m.getSchemaName());
        String table = environmentSubstitute(m.getTableName());
        String[] source = m.getFieldStream(), target = m.getFieldDatabase();
        if (source == null || target == null || source.length != target.length || source.length == 0)
            throw new KettleException("Map at least one field");
        operation = m.operation;
        Set<String> selected = m.lengths.targets;
        if (operation != Operation.INSERT) {
            if (m.truncateTable() || m.mode == WriteSelection.Mode.BULK || !m.commitRows.isEmpty()
                    || m.binaryCopy || m.doubleBuffer)
                throw new KettleException("Truncate, BULK and COPY options require INSERT");
            try {
                Set<String> keys = KeySql.validate(operation, m.keys, Arrays.asList(target));
                if (operation == Operation.DELETE && m.lengths.enabled) {
                    selected = new HashSet<>(selected);
                    selected.retainAll(keys);
                }
            }
            catch (IllegalArgumentException e) { throw new KettleException(e.getMessage()); }
        }
        indexes = new int[source.length];
        fields = new ValueMetaInterface[source.length];
        int[] encoded = new int[source.length];
        int[] plain = new int[source.length];
        int count = 0, plainCount = 0;
        List<WritePlan.Column> columns = new ArrayList<>();
        for (int i = 0; i < source.length; i++) {
            indexes[i] = getInputRowMeta().indexOfValue(source[i]);
            if (indexes[i] < 0) throw new KettleException("Missing input field " + source[i]);
            fields[i] = getInputRowMeta().getValueMeta(indexes[i]);
            if (fields[i].getStorageType() != ValueMetaInterface.STORAGE_TYPE_NORMAL)
                encoded[count++] = i;
            else plain[plainCount++] = i;
            columns.add(new WritePlan.Column(i, target[i]));
        }
        direct = Arrays.copyOf(plain, plainCount);
        decode = Arrays.copyOf(encoded, count);
        session = PdiWriteSession.openMapped(getTrans(), this, getPartitionID(),
                m, size, schema, table, fields);
        if (session.lengthColumns() != null) {
            lengths = LengthValidator.prepare(selected, session.lengthColumns(), indexes, fields);
            int active = lengths == null ? 0 : lengths.size();
            if (active < selected.size())
                logBasic("WARNING: Ferron length checks active=" + active + " selected=" + selected.size()
                        + ". Check string input types and destination lengths.");
        }
        executor = new WriteExecutor(session);
        catalog = session.catalog();
        plan = new WritePlan(schema == null || schema.isEmpty() ? null : schema,
                table, columns, session.transaction());
        WriteSelection choice = operation != Operation.INSERT ? session.selectKeyed(plan, m)
                : session.select(plan, m.mode, !m.commitRows.isEmpty(), m.truncateTable());
        if (choice.mode == WriteSelection.Mode.JDBC || choice.mode == WriteSelection.Mode.BATCH) {
            jdbcRows = new JdbcRows(indexes.length);
            pending = jdbcRows;
            if (Boolean.parseBoolean(getVariable("FERRON_OUTPUT_RANGE_COPY")))
                copyOffset = JdbcRows.contiguousOffset(indexes, decode.length);
            if (choice.mode == WriteSelection.Mode.BATCH) {
                session.limitBatchSize(getVariable("FERRON_JDBC_BATCH_LIMIT"));
                if (m.adaptiveStrategy != AdaptiveStrategy.OFF) {
                    session.setAdaptiveStrategy(m.adaptiveStrategy);
                    logBasic("Ferron adaptive JDBC batches enabled. Strategy=" + m.adaptiveStrategy + ". Commit interval unchanged.");
                }
                if (Boolean.parseBoolean(getVariable("FERRON_OUTPUT_PROFILE"))) {
                    profile = session.enableBatchProfile();
                    inputProfile = new InputQueueProfile();
                }
            }
        }
        logBasic("Ferron " + operation + " requested=" + m.mode + " selected=" + choice.mode + " reason=" + choice.reason);
        if (operation == Operation.INSERT) session.configureParameters(fields);
        if (m.truncateTable()) session.truncateBeforeFirstWrite(plan);
        if ((m.binaryCopy || m.doubleBuffer) && m.commitRows.isEmpty())
            throw new KettleException("Set Stream commit for binary COPY or double buffering");
        if (!m.commitRows.isEmpty())
            stream = session.openStream(Integer.parseInt(environmentSubstitute(m.commitRows)), m.bufferKiB, m.binaryCopy, m.doubleBuffer);
    }

    private void streamRows(boolean finish) throws KettleException {
        try {
            long count = finish ? stream.finish(stopped) : stream.accept(pending, stopped);
            for (long i = 0; i < count; i++) incrementLinesOutput();
            pending.clear();
            if (finish) logBasic(stream.profile());
        } catch (Exception error) {
            throw new KettleException("COPY failed." + WriteDiagnostic.describe(error, catalog, plan)
                    + " " + stream.profile() + ". Check destination before retry.");
        }
    }

    private void flush() throws KettleException {
        if (pending.isEmpty()) return;
        long rateStart = profile == null ? 0 : System.nanoTime();
        rate.await(pending, cancelWait);
        if (profile != null) profile.rateChecked(System.nanoTime() - rateStart);
        if (stream != null) {
            streamRows(false);
            return;
        }
        try {
            executor.executeMapped(plan, pending, stopped);
            setLinesOutput(getLinesOutput() + pending.size());
            pending.clear();
        } catch (WriteFailure failure) {
            throw new KettleException("Ferron " + operation + " failed (" + failure.reason + ")."
                    + WriteDiagnostic.describe(failure, catalog, plan)
                    + " committed=" + failure.result.committed + " rolledBack=" + failure.result.rolledBack
                    + " unknown=" + failure.result.unknown + " pending=" + failure.result.pending
                    + ". Check destination before retry.");
        }
    }

    @Override public boolean processRow(StepMetaInterface meta, StepDataInterface data) throws KettleException {
        // The first row determines the strategy, so its initial wait is excluded.
        if (inputProfile != null && inputProfile.sampleDue()) inputProfile.sample(rowsetInputSize());
        long inputStart = profile == null ? 0 : System.nanoTime();
        Object[] row = getRow();
        if (profile != null) {
            long elapsed = System.nanoTime() - inputStart;
            profile.received(elapsed);
            inputProfile.received(elapsed);
        }
        if (row == null) {
            if (!isStopped() && getTrans().getErrors() == 0) {
                flush();
                if (lengths != null && getLinesRejected() > 0)
                    logBasic("WARNING: Ferron length validation rejected=" + getLinesRejected());
                if (profile != null) logBasic("Ferron BATCH profile " + profile + " " + inputProfile);
                if (stream != null) streamRows(true);
            } else if (stream != null) {
                abortStream();
            }
            if (session != null) session.close();
            setOutputDone();
            return false;
        }
        if (session == null) begin((FerronOutputMeta) meta);
        long start = profile == null ? 0 : System.nanoTime();
        if (lengths != null) {
            LengthValidator.Failure failure = lengths.firstFailure(row);
            if (failure != null) {
                if (getStepMeta().isDoingErrorHandling()) {
                    // PDI counts the rejection and applies the configured error thresholds.
                    putError(getInputRowMeta(), row, 1L,
                            "Field length exceeded: limit=" + failure.limit + " actual=" + failure.actual,
                            failure.target, "FERRON_LENGTH_EXCEEDED");
                } else {
                    incrementLinesRejected();
                }
                if (getLinesRejected() == 1)
                    logBasic("WARNING: First length rejection. Column=" + failure.target
                            + " limit=" + failure.limit + " actual=" + failure.actual);
                return true;
            }
        }
        if (copyOffset >= 0) {
            jdbcRows.copyFrom(row, copyOffset);
        } else {
            Object[] values = jdbcRows == null ? new Object[indexes.length] : jdbcRows.acquire();
            for (int i : direct) values[i] = row[indexes[i]];
            for (int i : decode) values[i] = fields[i].convertToNormalStorageType(row[indexes[i]]);
            if (jdbcRows == null) pending.add(values);
        }
        if (profile != null) profile.prepared(System.nanoTime() - start);
        if (pending.size() >= size) flush();
        return true;
    }

    private void abortStream() {
        try { stream.close(); }
        catch (Exception error) {
            logError("COPY cleanup failed. Verify destination.");
            setErrors(1);
        }
    }

    @Override public void dispose(StepMetaInterface meta, StepDataInterface data) {
        if (jdbcRows == null) pending.clear();
        else jdbcRows.release();
        if (stream != null) abortStream();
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
