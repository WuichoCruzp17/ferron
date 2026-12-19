package ferron.pentaho.output;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import static ferron.database.jdbc.WriteSelection.Mode.*;

/** Timed adapter writes, excluding PDI startup, metadata, verification and cleanup. */
final class LocalInfileTest {
    static void run(Connection db, Statement sql, String table, String text, BigDecimal amount) throws Exception {
        WritePlan plan = new WritePlan(null, table, Arrays.asList(new WritePlan.Column(0,"K"),
                new WritePlan.Column(1,"TXT"), new WritePlan.Column(2,"AMOUNT")), WritePlan.Transaction.WRITER_MANAGED);
        int[] types = Destination.types(db,null,table,new String[]{"K","TXT","AMOUNT"});
        int size = 1000;
        WriteSelection bulk = PdiWriteSession.choose(db,plan,types,size,BULK,false,false);
        WriteSelection batch = PdiWriteSession.choose(db,plan,types,size,BATCH,false,false);
        if (PdiWriteSession.choose(db,plan,types,size,AUTO,false,true).mode != BATCH)
            throw new AssertionError("TRUNCATE requires compatible writer");
        try {
            new WriteExecutor(bulk.strategy).execute(plan,Arrays.asList(
                    new Object[]{1,text,amount}, new Object[]{2,String.join("",Collections.nCopies(110,"z")),amount}),
                    () -> false);
            throw new AssertionError("Truncation not rejected");
        } catch (WriteFailure expected) {
            if (expected.result.rolledBack != 2) throw expected;
        }
        try (ResultSet r = sql.executeQuery("SELECT COUNT(*) FROM "+table)) {
            if (!r.next() || r.getInt(1)!=0) throw new AssertionError("Partial load");
        }
        System.out.println("WARNING rollback passed");
        List<Object[]> data = new ArrayList<>();
        for (int i=1; i<=10000; i++) data.add(new Object[]{i,text+i,amount});
        for (int round=0; round<=3; round++) {
            for (WriteSelection choice : round%2==0 ? Arrays.asList(bulk,batch) : Arrays.asList(batch,bulk)) {
                WriteExecutor executor = new WriteExecutor(choice.strategy);
                int n = round==0 ? size : data.size();
                long start = System.nanoTime();
                for (int pos=0; pos<n; pos+=size)
                    if (executor.execute(plan,data.subList(pos,pos+size),()->false).committed != size)
                        throw new AssertionError("Unconfirmed batch");
                long us = (System.nanoTime()-start)/1000;
                try (ResultSet r = sql.executeQuery("SELECT * FROM "+table+" ORDER BY 1")) {
                    for (int i=1; i<=n; i++)
                        if (!r.next() || r.getInt(1)!=i || !(text+i).equals(r.getString(2))
                                || amount.compareTo(r.getBigDecimal(3))!=0)
                            throw new AssertionError("Data mismatch at "+i);
                    if (r.next()) throw new AssertionError("Unexpected extra row");
                }
                sql.executeUpdate("DELETE FROM "+table);
                if (round>0) System.out.println("LOCAL_RESULT "+round+" "+choice.mode+" "+n+" "+us);
            }
        }
    }
}
