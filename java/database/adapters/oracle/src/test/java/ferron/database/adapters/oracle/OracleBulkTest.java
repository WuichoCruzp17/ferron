package ferron.database.adapters.oracle;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OracleBulkTest {
    final WritePlan plan=new WritePlan(null,"T",Collections.singletonList(new WritePlan.Column(0,"ID")),
            WritePlan.Transaction.WRITER_MANAGED);

    @Test void bindValues() throws Exception {
        BigDecimal n=new BigDecimal("12345678901234567890.123");
        assertArrayEquals(new Object[]{n,null},OracleBulk.column(Arrays.asList(new Object[]{n},new Object[]{null}),0,Types.NUMERIC,()->false));
        assertThrows(SQLException.class,()->OracleBulk.column(Collections.singletonList(new Object[]{"1E126"}),0,Types.NUMERIC,()->false));
        assertThrows(SQLException.class,()->OracleBulk.column(Collections.singletonList(new Object[]{String.join("",Collections.nCopies(2001,"\u00e9"))}),0,Types.VARCHAR,()->false));
        assertEquals("\"A\"\"B\"",OracleBulk.quote("A\"B"));
        assertTrue(OracleBulk.block(plan,new int[]{Types.INTEGER}).contains("FORALL i IN 1..a0.COUNT INSERT INTO \"T\" (\"ID\") VALUES (a0(i)); ? := SQL%ROWCOUNT;"));
    }

    @Test void explicitOnly() throws Exception {
        OracleBulk provider=new OracleBulk();
        try(Connection db=DriverManager.getConnection("jdbc:h2:mem:")) {
            assertNull(provider.probe(db,db,plan,new int[]{Types.DATE},1));
            assertNull(provider.probe(db,db,plan,new int[]{Types.INTEGER},32768));
            assertFalse(provider.automatic());
            assertEquals(WriteSelection.Mode.BATCH,WriteSelection.select(db,plan,new int[]{Types.INTEGER},1,
                WriteSelection.Mode.AUTO,Collections.singletonList(provider)).mode);
        }
    }

    @Test void failedCallRestoresConnection() throws Exception {
        try(Connection db=DriverManager.getConnection("jdbc:h2:mem:")) {
            OracleBulk.Writer writer=new OracleBulk.Writer(db,plan,db::createArrayOf,new int[]{Types.INTEGER});
            List<Object[]> rows=Collections.singletonList(new Object[]{1});
            assertEquals(WriteFailure.Reason.CANCELLED,assertThrows(WriteFailure.class,
                    ()->writer.write(plan,rows,()->true)).reason);
            assertEquals(WriteFailure.Reason.WRITE,assertThrows(WriteFailure.class,
                    ()->writer.write(plan,rows,()->false)).reason);
            assertTrue(db.getAutoCommit());
        }
    }
}
