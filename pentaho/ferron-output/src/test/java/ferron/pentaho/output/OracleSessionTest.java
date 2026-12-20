package ferron.pentaho.output;

import ferron.database.adapters.oracle.OracleBulk;
import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;

public final class OracleSessionTest {
    public static void main(String[] args) throws Exception {
        Class.forName("oracle.jdbc.OracleDriver");
        boolean found=false;
        for(WriteSelection.BulkProvider<?> p:ServiceLoader.load(WriteSelection.BulkProvider.class)) {
            if(p instanceof OracleBulk) {
                p.api().getMethod("createOracleArray",String.class,Object.class);
                found=true;
            }
        }
        if(!found) throw new AssertionError("Missing Oracle adapter");
        System.out.println("Oracle adapter and JDBC API detected");
        if(args.length==0) return;
        if(!Arrays.equals(args,new String[]{"--live"})) throw new IllegalArgumentException();
        String user=System.getenv("FERRON_ORACLE_USER");
        if(user==null || !user.matches("FERRON_TEST_[A-Z0-9]+")) throw new IllegalArgumentException("Test account required");
        try(Connection db=DriverManager.getConnection("jdbc:oracle:thin:@//localhost:1521/FREEPDB1",
                user,System.getenv("FERRON_ORACLE_PASSWORD")); Statement s=db.createStatement()) {
            String table="FT"+UUID.randomUUID().toString().replace("-","").substring(0,20).toUpperCase(Locale.ROOT);
            s.execute("CREATE GLOBAL TEMPORARY TABLE "+table+
                " (ID NUMBER PRIMARY KEY, TXT VARCHAR2(100), AMT NUMBER(30,9)) ON COMMIT PRESERVE ROWS");
            try {
                for(WriteSelection.Mode mode:Arrays.asList(WriteSelection.Mode.JDBC,WriteSelection.Mode.BATCH,WriteSelection.Mode.BULK)) {
                    run(db,s,table,mode);
                    s.execute("TRUNCATE TABLE "+table);
                }
            } finally {
                if(db.getAutoCommit()) {
                    s.execute("TRUNCATE TABLE "+table);
                    s.execute("DROP TABLE "+table);
                }
            }
        }
    }

    private static void run(Connection db,Statement s,String table,WriteSelection.Mode mode) throws Exception {
        WritePlan plan=new WritePlan(null,table,Arrays.asList(new WritePlan.Column(0,"ID"),
            new WritePlan.Column(1,"TXT"),new WritePlan.Column(2,"AMT")),WritePlan.Transaction.WRITER_MANAGED);
        WriteStrategy writer=PdiWriteSession.choose(db,plan,new int[]{Types.NUMERIC,Types.VARCHAR,Types.NUMERIC},
                1000,mode,false,false).strategy;
        List<Object[]> rows=new ArrayList<>();
        for(int i=0;i<10000;i++) rows.add(new Object[]{i,i%7==0?null:"M\u00e9xico "+i,BigDecimal.valueOf(i,9)});
        long start=System.nanoTime();
        for(int i=0;i<rows.size();i+=1000)
            if(writer.write(plan,rows.subList(i,i+1000),()->false).committed!=1000) throw new AssertionError();
        long elapsed=System.nanoTime()-start;
        if(mode==WriteSelection.Mode.BULK) {
            try {
                writer.write(plan,Arrays.asList(new Object[]{10000,"rollback",0},rows.get(0)),()->false);
                throw new AssertionError("Duplicate accepted");
            } catch(WriteFailure failure) {
                if(failure.result.rolledBack!=2 || !db.getAutoCommit()) throw failure;
            }
        }
        try(ResultSet r=s.executeQuery("SELECT ID,TXT,AMT FROM "+table+" ORDER BY ID")) {
            for(Object[] row:rows)
                if(!r.next() || r.getInt(1)!=(Integer)row[0] || !Objects.equals(row[1],r.getString(2))
                        || ((BigDecimal)row[2]).compareTo(r.getBigDecimal(3))!=0) throw new AssertionError("Mismatch");
            if(r.next()) throw new AssertionError("Extra rows");
        }
        System.out.println(mode+" verified rows="+rows.size()+" elapsedMs="+elapsed/1e6);
    }
}
