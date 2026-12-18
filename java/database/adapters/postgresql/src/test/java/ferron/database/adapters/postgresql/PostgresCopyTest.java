package ferron.database.adapters.postgresql;

import ferron.database.core.*;
import org.junit.jupiter.api.Test;
import java.sql.*;
import ferron.database.jdbc.WriteSelection;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class PostgresCopyTest {
    private WritePlan plan(WritePlan.Transaction tx) {
        return new WritePlan("s", "t", Collections.singletonList(new WritePlan.Column(0, "a\"b")), tx);
    }

    @Test void escapingAndDate() {
        byte[] b = CopyCsv.encode(Collections.singletonList(new Object[]{
                null, "", "a,\"b\r\n東京", java.sql.Date.valueOf("2024-02-29")}),
                new int[]{12,12,12,Types.DATE}, () -> false);
        assertEquals(",\"\",\"a,\"\"b\r\n東京\",\"2024-02-29\"\n", new String(b, UTF_8));
        assertTrue(PostgresCopy.sql(plan(WritePlan.Transaction.WRITER_MANAGED))
                .startsWith("COPY \"s\".\"t\" (\"a\"\"b\") FROM STDIN"));
        assertFalse(CopyCsv.supported(Types.BINARY));
    }

    @Test void sharedTransactionRemainsOpen() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:"); Statement s = c.createStatement()) {
            s.execute("create table t(id int)");
            c.setAutoCommit(false);
            WritePlan p = plan(WritePlan.Transaction.CALLER_MANAGED);
            WriteStrategy w = new PostgresCopy.Writer(c,p,new int[]{4}, in -> s.executeUpdate("insert into t values(1)"));
            assertEquals(1, w.write(p,Collections.singletonList(new Object[]{1}), () -> false).pending);
            c.rollback();
            try (ResultSet r = s.executeQuery("select * from t")) { assertFalse(r.next()); }
        }
    }

    @Test void countMismatchRollsBack() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:")) {
            WritePlan p = plan(WritePlan.Transaction.WRITER_MANAGED);
            WriteStrategy w = new PostgresCopy.Writer(c,p,new int[]{4}, in -> 0);
            WriteFailure f = assertThrows(WriteFailure.class, () ->
                    w.write(p,Collections.singletonList(new Object[]{1}), () -> false));
            assertEquals(1, f.result.rolledBack);
            assertTrue(c.getAutoCommit());
        }
    }

    @Test void cancelledBeforeSend() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:")) {
            WritePlan p = plan(WritePlan.Transaction.WRITER_MANAGED);
            WriteStrategy w = new PostgresCopy.Writer(c,p,new int[]{4}, in -> {
                throw new AssertionError("Cancelled COPY sent data");
            });
            WriteFailure f = assertThrows(WriteFailure.class, () ->
                    w.write(p,Collections.singletonList(new Object[]{1}), () -> true));
            assertEquals(WriteFailure.Reason.CANCELLED, f.reason);
            assertEquals(1, f.result.unsent);
            assertTrue(c.getAutoCommit());
        }
    }

    @Test void discoversProviderWithoutPgJdbc() throws Exception {
        try (Connection c = DriverManager.getConnection("jdbc:h2:mem:")) {
            WritePlan p = plan(WritePlan.Transaction.WRITER_MANAGED);
            java.util.List<WriteSelection.BulkProvider<?>> providers =
                    new java.util.ArrayList<>();
            for (WriteSelection.BulkProvider<?> provider :
                    java.util.ServiceLoader.load(WriteSelection.BulkProvider.class))
                providers.add(provider);
            assertTrue(providers.stream().anyMatch(PostgresCopy.class::isInstance));
            assertEquals(WriteSelection.Mode.BATCH,
                    WriteSelection.select(c, p, new int[]{4}, 1,
                            WriteSelection.Mode.AUTO, providers).mode);
        }
    }
}
