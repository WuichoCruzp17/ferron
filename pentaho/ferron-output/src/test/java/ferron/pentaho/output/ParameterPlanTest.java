package ferron.pentaho.output;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection.Mode;
import java.math.BigDecimal;
import java.sql.*;
import java.util.Arrays;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.core.row.value.*;
import org.pentaho.di.trans.Trans;

final class ParameterPlanTest {
    private static void verifyBindings(DatabaseMeta db, Connection observer) throws Exception {
        ValueMetaString trimmed = new ValueMetaString("trimmed");
        trimmed.setTrimType(ValueMetaInterface.TRIM_TYPE_BOTH);
        ValueMetaString padded = new ValueMetaString("padded");
        padded.setLength(5);
        padded.setOutputPaddingEnabled(true);
        ValueMetaInterface[] fields = {new ValueMetaString("text"), trimmed, padded,
                new ValueMetaBigNumber("amount"), new ValueMetaBinary("bytes"),
                new ValueMetaBoolean("flag"), new ValueMetaBoolean("character")};
        int[] types = {Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.DECIMAL,
                Types.VARBINARY, Types.BOOLEAN, Types.CHAR};
        PdiParameterBinder binder = new PdiParameterBinder(db, fields, types);
        try (PreparedStatement s = observer.prepareStatement("SELECT ?,?,?,?,?,?,?")) {
            if (!binder.bind(s,1,"  plain  ") || binder.bind(s,4,new BigDecimal("3.50"))
                    || binder.bind(s,5,new byte[]{1}) || binder.bind(s,6,true) == db.supportsBooleanDataType())
                throw new AssertionError("Unexpected direct binding decision");
            if (!binder.bind(s,2,"  abc ") || !binder.bind(s,3,"xy")
                    || !binder.bind(s,7,true))
                throw new AssertionError("Lost PDI conversion");
            s.setBigDecimal(4,BigDecimal.ONE);
            s.setBytes(5,new byte[0]);
            s.setBoolean(6,true);
            try (ResultSet rs=s.executeQuery()) {
                if (!rs.next() || !"  plain  ".equals(rs.getString(1)) || !"abc".equals(rs.getString(2)) || !"xy   ".equals(rs.getString(3)))
                    throw new AssertionError("Lost trimming or padding");
            }
            if (!binder.bind(s,1,"")) throw new AssertionError("Lost empty string conversion");
        }
    }

    static void run(Trans trans, DatabaseMeta db, Connection observer) throws Exception {
        verifyBindings(db, observer);
        String[] names = {"ID", "N", "D", "TXT", "F"};
        ValueMetaInterface[] fields = {new ValueMetaString("ID"), new ValueMetaInteger("N"),
                new ValueMetaBigNumber("D"), new ValueMetaString("TXT"), new ValueMetaNumber("F")};
        try (Statement sql = observer.createStatement()) {
            sql.execute("CREATE TABLE PARAMS(ID INTEGER PRIMARY KEY, N BIGINT, D DECIMAL(30,9), TXT VARCHAR(40), F DOUBLE)");
            TableMetadataCache.Lookup lookup = new TableMetadataCache.Lookup(db.getName(), "PUBLIC", "PARAMS",
                    names, names, fields);
            TableMetadataCache saved = TableMetadataCache.repository(lookup.capture(observer,false).xml());
            if (!saved.reusable()) throw new AssertionError("Snapshot lost");
            FerronOutputMeta step = new FerronOutputMeta();
            step.setDefault();
            step.setDatabaseMeta(db);
            step.setFieldDatabase(names);
            step.setFieldStream(names);
            BigDecimal amount = new BigDecimal("12345678901234567890.123456789");
            long integer = 9007199254740993L;
            for (Mode mode : new Mode[]{Mode.JDBC, Mode.BATCH}) {
                for (TableMetadataCache cache : new TableMetadataCache[]{TableMetadataCache.OFF, saved}) {
                    step.cache = cache;
                    sql.execute("DELETE FROM PARAMS");
                    try (PdiWriteSession session = PdiWriteSession.openMapped(trans, trans, null, step, 2,
                            "PUBLIC", "PARAMS", fields)) {
                        WritePlan plan = new WritePlan("PUBLIC", "PARAMS", Arrays.asList(
                                new WritePlan.Column(0,"ID"), new WritePlan.Column(1,"N"),
                                new WritePlan.Column(2,"D"), new WritePlan.Column(3,"TXT"),
                                new WritePlan.Column(4,"F")), session.transaction());
                        session.select(plan, mode, false, false);
                        session.configureParameters(fields);
                        WriteExecutor executor = new WriteExecutor(session);
                        for (int i = 1; i <= 3; i += 2) {
                            executor.executeMapped(plan, Arrays.asList(
                                new Object[]{String.valueOf(i),integer,amount,"M\u00e9xico",-0.125d},
                                new Object[]{String.valueOf(i+1),null,null,null,null}), () -> false);
                        }
                    }
                    try (ResultSet rows = sql.executeQuery("SELECT * FROM PARAMS ORDER BY ID")) {
                        for (int id = 1; id <= 4; id++) {
                            if (!rows.next() || rows.getInt(1)!=id) throw new AssertionError("ID mismatch");
                            if (id % 2 == 0) {
                                for (int k=2;k<=5;k++)
                                    if (rows.getObject(k)!=null) throw new AssertionError("Null lost");
                            } else if (rows.getLong(2)!=integer || !amount.equals(rows.getBigDecimal(3))
                                    || !"M\u00e9xico".equals(rows.getString(4)) || rows.getDouble(5)!=-0.125d)
                                throw new AssertionError("Parameter mismatch " + mode);
                        }
                        if (rows.next()) throw new AssertionError("Extra row");
                    }
                }
            }
        }
        System.out.println("Prepared JDBC and BATCH parameters with cached and live metadata passed");
    }
}
