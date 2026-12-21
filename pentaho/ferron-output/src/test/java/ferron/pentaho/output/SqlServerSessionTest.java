package ferron.pentaho.output;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.database.*;
import org.pentaho.di.trans.TransMeta;
import static ferron.database.jdbc.WriteSelection.Mode.*;

/** One Windows-authenticated session. All DDL and DML target local # tables. */
public final class SqlServerSessionTest {
    static final String URL = "jdbc:sqlserver://localhost:1433;databaseName=tempdb;integratedSecurity=true;"
            + "encrypt=true;trustServerCertificate=true;loginTimeout=5;applicationName=FerronSessionTest";
    static final String[] names={"K","TXT","AMOUNT","FLAG","D","BIN","N","LABEL","S"};
    static final BigDecimal amount=new BigDecimal("12345678901234567890.123456789");
    static final java.sql.Date day=java.sql.Date.valueOf("2024-02-29");

    static Object[] row(int i) {
        return new Object[]{(long)i,i%2==0 ? null : "M\u00e9xico \u6771 "+i,amount,i%2==0,day,
                new byte[]{0,1,-1},9007199254740993L,"abc",12};
    }

    static void verify(Statement s,int count) throws Exception {
        try (ResultSet r=s.executeQuery("SELECT K,TXT,AMOUNT,FLAG,D,BIN,N,LABEL,S FROM #FerronSession ORDER BY K")) {
            for (int i=1;i<=count;i++) {
                Object[] expected=row(i);
                if (!r.next() || r.getInt(1)!=i || !Objects.equals(expected[1],r.getString(2))
                        || !amount.equals(r.getBigDecimal(3)) || r.getBoolean(4)!=(Boolean)expected[3]
                        || !day.equals(r.getDate(5)) || !Arrays.equals((byte[])expected[5],r.getBytes(6))
                        || r.getLong(7)!=(Long)expected[6] || !"abc".equals(r.getString(8)) || r.getInt(9)!=12)
                    throw new AssertionError("Mismatch "+i);
            }
            if (r.next()) throw new AssertionError("Unexpected row");
        }
    }

    static void run(Connection db) throws Exception {
        if (!"tempdb".equalsIgnoreCase(db.getCatalog())) throw new AssertionError("Expected tempdb");
        System.out.println("VERSION "+db.getMetaData().getDatabaseProductVersion()+" / "+db.getMetaData().getDriverVersion());
        try (Statement s=db.createStatement()) {
            s.execute("CREATE TABLE #FerronSession (TXT nvarchar(100) DEFAULT 'default',K int PRIMARY KEY CHECK(K>0),"
                    +"AMOUNT decimal(30,9),FLAG bit,D date,BIN varbinary(8),N bigint,LABEL varchar(10),S smallint)");
            List<WritePlan.Column> columns=new ArrayList<>();
            for (int i=0;i<names.length;i++) columns.add(new WritePlan.Column(i,names[i]));
            WritePlan plan=new WritePlan(null,"#FerronSession",columns,WritePlan.Transaction.WRITER_MANAGED);
            int[] types=Destination.types(db,null,plan.table,names);
            System.out.println("TYPES "+Arrays.toString(types));
            WriteSelection selected=PdiWriteSession.choose(db,plan,types,1000,AUTO,false,false);
            if (selected.mode!=BULK) throw new AssertionError("Expected BULK, got "+selected.mode);
            WriteExecutor bulk=new WriteExecutor(selected.strategy);
            WriteExecutor batch=new WriteExecutor(PdiWriteSession.choose(db,plan,types,1000,BATCH,false,false).strategy);
            s.execute("CREATE TABLE #FerronFallback (K int IDENTITY, T datetime2)");
            for (String column : new String[]{"K","T"}) {
                WritePlan fallback=new WritePlan(null,"#FerronFallback",Collections.singletonList(
                        new WritePlan.Column(0,column)),plan.transaction);
                int[] t=Destination.types(db,null,fallback.table,new String[]{column});
                if (PdiWriteSession.choose(db,fallback,t,1000,AUTO,false,false).mode!=BATCH)
                    throw new AssertionError("Expected BATCH");
            }
            for (WriteExecutor writer : Arrays.asList(bulk,batch)) {
                writer.execute(plan,Arrays.asList(row(1),row(2)),()->false);
                verify(s,2);
                for (int bad : new int[]{2,-1}) {
                    try {
                        writer.execute(plan,Arrays.asList(row(3),row(bad)),()->false);
                        throw new AssertionError("Expected constraint failure");
                    } catch (WriteFailure failure) {
                        if (!db.getAutoCommit() || failure.result.rolledBack!=2) throw failure;
                    }
                    verify(s,2);
                }
                s.executeUpdate("DELETE FROM #FerronSession");
            }
            System.out.println("PASS mapping nulls data identity timestamp duplicate check rollback");
            List<Object[]> rows=new ArrayList<>();
            for (int i=1;i<=10000;i++) rows.add(row(i));
            for (int round=0;round<=3;round++) {
                for (WriteExecutor writer : round%2==0 ? Arrays.asList(batch,bulk) : Arrays.asList(bulk,batch)) {
                    int n=round==0?1000:rows.size();
                    long start=System.nanoTime();
                    for (int i=0;i<n;i+=1000)
                        if (writer.execute(plan,rows.subList(i,i+1000),()->false).committed!=1000)
                            throw new AssertionError("Wrong count");
                    long us=(System.nanoTime()-start)/1000;
                    verify(s,n);
                    s.executeUpdate("DELETE FROM #FerronSession");
                    if (round>0) System.out.println("RESULT "+round+","+(writer==bulk?"BULK":"BATCH")+","+n+","+us);
                }
            }
        }
    }

    public static void main(String[] args) {
        try {
            KettleEnvironment.init();
            DatabaseMeta meta=new DatabaseMeta("Session","GENERIC","Native","","","","","");
            meta.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_URL,URL);
            meta.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_DRIVER_CLASS,"com.microsoft.sqlserver.jdbc.SQLServerDriver");
            Database database=new Database(new TransMeta(),meta);
            try {
                database.connect();
                run(database.getConnection());
            } finally { database.closeConnectionOnly(); }
            System.exit(0);
        } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
