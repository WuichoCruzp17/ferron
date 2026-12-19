package ferron.database.adapters.sqlserver;

import ferron.database.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SqlServerBulkTest {
    private final WritePlan plan = new WritePlan(null,"T",Collections.singletonList(
            new WritePlan.Column(0,"ID")), WritePlan.Transaction.WRITER_MANAGED);
    private final List<Object[]> rows = Arrays.asList(new Object[]{1L}, new Object[]{2L});

    @Test void overflowAndCancellation() throws Exception {
        BulkRows data = new BulkRows(plan,new int[]{Types.INTEGER},new int[]{10},new int[]{0},
                Collections.singletonList(new Object[]{Long.MAX_VALUE}),()->false);
        assertTrue(data.next());
        assertThrows(SQLException.class,data::row);
        assertThrows(SQLException.class,()->new BulkRows(plan,new int[]{Types.INTEGER},
                new int[]{10},new int[]{0},rows,()->true).next());
        assertFalse(BulkRows.supported(Types.TIMESTAMP));
        assertEquals("[a]]b]",SqlServerBulk.quote("a]b"));
    }

    @Test void incompleteTransferRollsBack() throws Exception {
        try (Connection c=DriverManager.getConnection("jdbc:h2:mem:"); Statement s=c.createStatement()) {
            s.execute("CREATE TABLE T(ID INT)");
            WriteStrategy writer = new SqlServerBulk.Writer(c,plan,()->new SqlServerBulk.Transfer() {
                public void send(BulkRows data) throws SQLException {
                    data.next();
                    s.executeUpdate("INSERT INTO T VALUES ("+data.row()[0]+")");
                }
                public void close() {}
            },new int[]{Types.INTEGER},new int[]{10},new int[]{0});
            WriteFailure failure=assertThrows(WriteFailure.class,()->writer.write(plan,rows,()->false));
            assertEquals(2,failure.result.rolledBack);
            assertTrue(c.getAutoCommit());
            try (ResultSet r=s.executeQuery("SELECT COUNT(*) FROM T")) {
                assertTrue(r.next());
                assertEquals(0,r.getInt(1));
            }
        }
    }
}
