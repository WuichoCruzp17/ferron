package ferron.pentaho.output;

import java.math.BigDecimal;
import java.sql.*;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.util.Arrays;
import org.pentaho.di.core.database.*;
import org.pentaho.di.core.plugins.*;
import org.pentaho.di.core.row.RowMeta;
import org.pentaho.di.core.row.value.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.trans.steps.injector.InjectorMeta;
import org.pentaho.di.trans.steps.tableoutput.TableOutputMeta;

/** Run both installed step implementations against the same typed PDI rows. */
final class OutputTypeParityTest {
    static void run(Statement sql, String url) throws Exception {
        String ddl = "(K INTEGER PRIMARY KEY, TXT VARCHAR(100), N BIGINT, F DOUBLE, " +
                "D DECIMAL(30,9), DAYVAL DATE, TS TIMESTAMP(9), FLAG BOOLEAN, BIN VARBINARY(100))";
        sql.execute("CREATE TABLE NATIVE_TYPES " + ddl);
        sql.execute("CREATE TABLE FERRON_TYPES " + ddl);
        compare(sql, url, true);
        sql.executeUpdate("DELETE FROM FERRON_TYPES");
        sql.executeUpdate("DELETE FROM NATIVE_TYPES");
        compare(sql, url, false);
    }

    private static void compare(Statement sql, String url, boolean batch) throws Exception {
        for (String id : new String[]{"TableOutput", "FerronOutput"}) {
            TransMeta meta = new TransMeta();
            meta.setName(id + " type parity");
            DatabaseMeta db = new DatabaseMeta("Local", "GENERIC", "Native", "", "", "", "sa", "");
            db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_URL, url);
            db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_DRIVER_CLASS, "org.h2.Driver");
            meta.addDatabase(db);
            RowMeta fields = new RowMeta();
            fields.addValueMeta(new ValueMetaInteger("K"));
            fields.addValueMeta(new ValueMetaString("TXT"));
            fields.addValueMeta(new ValueMetaInteger("N"));
            fields.addValueMeta(new ValueMetaNumber("F"));
            fields.addValueMeta(new ValueMetaBigNumber("D"));
            fields.addValueMeta(new ValueMetaDate("DAYVAL"));
            fields.addValueMeta(new ValueMetaTimestamp("TS"));
            fields.addValueMeta(new ValueMetaBoolean("FLAG"));
            fields.addValueMeta(new ValueMetaBinary("BIN"));
            TableOutputMeta output = (TableOutputMeta)PluginRegistry.getInstance()
                    .loadClass(StepPluginType.class, id, StepMetaInterface.class);
            output.setDefault();
            output.setDatabaseMeta(db);
            output.setTableName(id.equals("TableOutput") ? "NATIVE_TYPES" : "FERRON_TYPES");
            output.setCommitSize(2);
            output.setUseBatchUpdate(batch);
            output.setSpecifyFields(true);
            output.setFieldDatabase(fields.getFieldNames());
            output.setFieldStream(fields.getFieldNames());
            InjectorMeta injector = new InjectorMeta();
            injector.setDefault();
            StepMeta source = new StepMeta("Injector", "source", injector);
            StepMeta sink = new StepMeta(id, "sink", output);
            meta.addStep(source);
            meta.addStep(sink);
            meta.addTransHop(new TransHopMeta(source, sink));
            if (!batch && id.equals("FerronOutput")) {
                String xml = meta.getXML().replace("<ferron_write_mode>AUTO", "<ferron_write_mode>JDBC");
                if (!xml.contains("<ferron_write_mode>JDBC")) throw new AssertionError("Missing mode");
                Path file = Paths.get("type-jdbc.ktr");
                Files.write(file, xml.getBytes(UTF_8));
                meta = new TransMeta(file.toString());
            }
            Trans trans = new Trans(meta);
            trans.prepareExecution(null);
            RowProducer rows = trans.addRowProducer("source", 0);
            trans.startThreads();
            rows.putRow(fields, new Object[]{1L, "M\u00e9xico \u6771", 9007199254740993L, -0.125,
                    new BigDecimal("12345678901234567890.123456789"), Date.valueOf("2024-02-29"),
                    Timestamp.valueOf("2024-02-29 12:34:56.123456789"), true, new byte[]{0,-1,10}});
            rows.putRow(fields, new Object[]{2L, "", 0L, 0d, BigDecimal.ZERO, null, null, false, new byte[0]});
            rows.putRow(fields, new Object[]{3L, null, null, null, null, null, null, null, null});
            rows.finished();
            trans.waitUntilFinished();
            if (trans.getErrors() != 0) throw new AssertionError(id + " failed");
        }
        try (ResultSet r = sql.executeQuery("SELECT a.*,b.* FROM NATIVE_TYPES a JOIN FERRON_TYPES b ON a.K=b.K ORDER BY a.K")) {
            for (int row = 1; row <= 3; row++) {
                if (!r.next() || r.getInt(1) != row) throw new AssertionError("Missing row");
                for (int col = 1; col <= 9; col++) {
                    if (!java.util.Objects.deepEquals(r.getObject(col), r.getObject(col+9)))
                        throw new AssertionError("Mismatch row " + row + " column " + col);
                    if (row == 3 && col > 1 && r.getObject(col+9) != null)
                        throw new AssertionError("Null lost");
                }
                if (row == 1 && (r.getLong(12) != 9007199254740993L ||
                        !new BigDecimal("12345678901234567890.123456789").equals(r.getBigDecimal(14)) ||
                        !Date.valueOf("2024-02-29").equals(r.getDate(15)) ||
                        r.getTimestamp(16).getNanos() != 123456789 ||
                        !Arrays.equals(r.getBytes(18),new byte[]{0,-1,10})))
                    throw new AssertionError("Lossy conversion");
            }
        }
        System.out.println("Table Output type parity passed " + (batch ? "BATCH" : "JDBC"));
    }
}
