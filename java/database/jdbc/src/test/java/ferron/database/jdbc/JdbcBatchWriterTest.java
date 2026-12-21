package ferron.database.jdbc;

import ferron.database.core.*;
import org.junit.jupiter.api.*;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static ferron.database.core.WritePlan.Transaction.*;
import static org.junit.jupiter.api.Assertions.*;

class JdbcBatchWriterTest {
    private Connection db;
    private final List<Object[]> rows = Arrays.asList(
            new Object[]{1, "A"}, new Object[]{2, "B"}, new Object[]{3, "C"});

    @BeforeEach void setup() throws SQLException {
        db = DriverManager.getConnection("jdbc:h2:mem:");
        try (Statement s = db.createStatement()) {
            s.execute("CREATE TABLE PEOPLE(ID INT PRIMARY KEY, NAME VARCHAR(80))");
        }
    }

    @AfterEach void close() throws SQLException { db.close(); }

    private WritePlan plan(WritePlan.Transaction mode) {
        return new WritePlan(null, "PEOPLE", Arrays.asList(
                new WritePlan.Column(0, "ID"), new WritePlan.Column(1, "NAME")), mode);
    }

    private WriteExecutor executor(Connection connection) {
        return new WriteExecutor(new JdbcBatchWriter(connection, 2, Types.INTEGER, Types.VARCHAR));
    }

    private int count() throws SQLException {
        try (Statement s = db.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM PEOPLE")) {
            r.next();
            return r.getInt(1);
        }
    }

    private interface Interceptor {
        Object invoke(Object target, Method method, Object[] args) throws Throwable;
    }

    private static <T> T intercept(Class<T> type, T target, Interceptor handler) {
        return type.cast(Proxy.newProxyInstance(JdbcBatchWriterTest.class.getClassLoader(),
                new Class<?>[]{type}, (proxy, method, args) -> {
                    try { return handler.invoke(target, method, args); }
                    catch (InvocationTargetException error) { throw error.getCause(); }
                }));
    }

    private Connection onBatch(Interceptor handler) {
        return intercept(Connection.class, db, (target, method, args) -> {
            Object value = method.invoke(target, args);
            if (!method.getName().equals("prepareStatement")) return value;
            return intercept(PreparedStatement.class, (PreparedStatement) value, (s, m, a) ->
                    m.getName().equals("executeBatch") ? handler.invoke(s, m, a) : m.invoke(s, a));
        });
    }

    @Test void onlySustainedSlownessChangesOptedInWriter() throws Exception {
        int base = 0;
        for (AdaptiveStrategy strategy : AdaptiveStrategy.values()) {
            List<Integer> sizes = new ArrayList<>();
            Connection tracked = onBatch((statement, method, args) -> {
                if (sizes.size() >= 5 && sizes.size() < 8) Thread.sleep(120);
                int[] counts = (int[]) method.invoke(statement, args);
                sizes.add(counts.length);
                return counts;
            });

            List<Object[]> values = new ArrayList<>();
            for (int id = 1; id <= 2304; id++) values.add(new Object[]{base + id, "name"});
            try (JdbcBatchWriter writer = new JdbcBatchWriter(tracked, 256, Types.INTEGER, Types.VARCHAR)) {
                writer.setAdaptiveStrategy(strategy);
                writer.write(plan(WRITER_MANAGED), values, () -> false);
                boolean reacts = strategy == AdaptiveStrategy.LATENCY || strategy == AdaptiveStrategy.BALANCED;
                assertEquals(reacts ? Arrays.asList(256,256,256,256,256,256,256,256,128,128) : java.util.Collections.nCopies(9, 256), sizes);
                base += 2304;
                assertEquals(base, count());
            }
        }
    }

    @Test void adaptiveWriterHonorsCapAndRollsBackPreviousSends() throws Exception {
        AtomicInteger sends = new AtomicInteger();
        Connection tracked = onBatch((s, m, a) -> {
            sends.incrementAndGet();
            return m.invoke(s, a);
        });
        try (JdbcBatchWriter writer = new JdbcBatchWriter(tracked, 800, Types.INTEGER, Types.VARCHAR)) {
            writer.limitBatchSize(2);
            writer.enableAdaptiveBatches();
            WritePlan plan = plan(WRITER_MANAGED);
            List<Object[]> duplicate = Arrays.asList(rows.get(0), rows.get(1), rows.get(0));
            assertThrows(WriteFailure.class, () -> writer.write(plan, duplicate, () -> false));
            assertEquals(2, sends.get());
            assertEquals(0, count());
            writer.write(plan, rows, () -> false);
            assertEquals(4, sends.get());
            assertEquals(3, count());
        }
    }

    @Test void smallerDriverBatchesStayInOneTransaction() throws Exception {
        AtomicInteger sends = new AtomicInteger();
        Connection tracked = onBatch((s, m, a) -> {
            sends.incrementAndGet();
            return m.invoke(s, a);
        });
        try (JdbcBatchWriter writer = new JdbcBatchWriter(tracked, 800, Types.INTEGER, Types.VARCHAR)) {
            assertThrows(IllegalArgumentException.class, () -> writer.limitBatchSize(0));
            writer.limitBatchSize(2);
            writer.limitBatchSize(900);
            WritePlan plan = plan(WRITER_MANAGED);
            List<Object[]> duplicate = Arrays.asList(rows.get(0), rows.get(1), rows.get(0));
            assertThrows(WriteFailure.class, () -> writer.write(plan, duplicate, () -> false));
            assertEquals(2, sends.get());
            assertEquals(0, count());
            BatchProfile profile = writer.enableBatchProfile();
            writer.write(plan, rows, () -> false);
            assertEquals(4, sends.get());
            assertEquals(3, count());
            assertTrue(profile.toString().contains("rows=3 batches=2 commits=1"));
        }
    }

    @Test void dedicatedSessionCommitsEachWriteWithOnePairOfModeChanges() throws Exception {
        List<String> calls = new ArrayList<>();
        Connection tracked = intercept(Connection.class, db, (target, method, args) -> {
            String name = method.getName();
            if (name.equals("setAutoCommit")) calls.add(args[0].toString());
            if (name.equals("commit") || name.equals("prepareStatement")) calls.add(name);
            return method.invoke(target, args);
        });
        WritePlan plan = plan(WRITER_MANAGED);
        try (JdbcBatchWriter writer = new JdbcBatchWriter(tracked, 2, Types.INTEGER, Types.VARCHAR)) {
            writer.enableDedicatedSession();
            for (Object[] row : rows) writer.write(plan, Collections.singletonList(row), () -> false);
            assertFalse(db.getAutoCommit());
        }
        assertEquals(Arrays.asList("false", "prepareStatement", "commit", "commit", "commit", "true"), calls);
        assertEquals(3, count());
    }

    @Test void dedicatedSessionDoesNotCommitOnFailedRollback() throws Exception {
        Connection tracked = intercept(Connection.class, db, (target, method, args) -> {
            if (method.getName().equals("rollback")) throw new SQLException("rollback failed");
            return method.invoke(target, args);
        });
        WritePlan plan = plan(WRITER_MANAGED);
        try (JdbcBatchWriter writer = new JdbcBatchWriter(tracked, 1, Types.INTEGER, Types.VARCHAR)) {
            writer.enableDedicatedSession();
            writer.write(plan, rows.subList(1, 2), () -> false);
            assertThrows(WriteFailure.class, () -> writer.write(plan, rows, () -> false));
        }
        assertFalse(db.getAutoCommit());
        db.rollback();
        assertEquals(1, count());
    }

    @Test void reuseOnlyWithinOnePlanAndCloseOnFailure() throws Exception {
        List<PreparedStatement> statements = new ArrayList<>();
        Connection tracked = intercept(Connection.class, db, (target, method, args) -> {
            Object value = method.invoke(target, args);
            if (method.getName().equals("prepareStatement")) statements.add((PreparedStatement)value);
            return value;
        });
        WritePlan first = plan(WRITER_MANAGED);
        try (JdbcBatchWriter writer = new JdbcBatchWriter(tracked, 2, Types.INTEGER, Types.VARCHAR)) {
            writer.enableStatementReuse();
            WriteExecutor executor = new WriteExecutor(writer);
            executor.executeMapped(first, rows.subList(0,1), () -> false);
            executor.executeMapped(first, rows.subList(1,2), () -> false);
            assertEquals(1, statements.size());
            assertFalse(statements.get(0).isClosed());
            WritePlan next = plan(WRITER_MANAGED);
            assertThrows(WriteFailure.class, () -> executor.executeMapped(next, rows.subList(0,1), () -> false));
            assertEquals(2, statements.size());
            assertTrue(statements.get(0).isClosed());
            assertTrue(statements.get(1).isClosed());
            assertEquals(2, count());
            assertTrue(db.getAutoCommit());
            executor.executeMapped(next, rows.subList(2,3), () -> false);
        }
        assertEquals(3, count());
        assertTrue(statements.get(2).isClosed());
        assertFalse(db.isClosed());
    }

    @Test void mappedRowsRequireExactWidthBeforeDispatch() throws Exception {
        WriteFailure failure = assertThrows(WriteFailure.class, () -> executor(db).executeMapped(
                plan(WRITER_MANAGED), Arrays.asList(rows.get(0), new Object[]{2}), () -> false));
        assertEquals(WriteFailure.Reason.INVALID_ROW, failure.reason);
        assertEquals(2, failure.result.unsent);
        assertEquals(0, count());
    }

    @Test void typedParametersPreserveNullsFallbackAndKeyOrder() throws Exception {
        List<String> calls = new ArrayList<>();
        PreparedStatement statement = intercept(PreparedStatement.class, null, (target, method, args) -> {
            calls.add(method.getName() + ":" + args[0] + ":" + args[1]);
            return null;
        });
        JdbcBindings bindings = new JdbcBindings(new int[]{Types.INTEGER, Types.VARCHAR, Types.BIGINT,
                Types.DOUBLE, Types.DECIMAL, Types.VARCHAR, Types.INTEGER});
        Object[] values = {7, "value", 9007199254740993L, -1.25, new BigDecimal("1.230"), null, "003"};
        bindings.bind(statement, values, null, new int[]{1,2,3,4,5,6,0});
        assertEquals(Arrays.asList("setString:1:value", "setLong:2:9007199254740993", "setDouble:3:-1.25",
                "setBigDecimal:4:1.230", "setNull:5:" + Types.VARCHAR, "setObject:6:003", "setInt:7:7"), calls);
    }

    @Test void canonicalIntegersAndDriverFallback() throws Exception {
        List<String> calls = new ArrayList<>();
        PreparedStatement statement = intercept(PreparedStatement.class, null, (target, method, args) -> {
            calls.add(method.getName() + ":" + args[1]);
            return null;
        });
        JdbcBindings bindings = new JdbcBindings(new int[]{Types.INTEGER});
        for (String text : Arrays.asList("0", "123", "-2147483648", "2147483647")) {
            bindings.bind(statement, new Object[]{text}, null);
            assertEquals("setInt:" + text, calls.remove(0));
        }
        for (String text : Arrays.asList("", "-", "-0", "00", "12.5", "+3", " 4", "2147483648",
                "-2147483649", "100000000000", "1e3", "2,000")) {
            bindings.bind(statement, new Object[]{text}, null);
            assertEquals("setObject:" + text, calls.remove(0));
        }
    }

    @Test void directBooleanAndBytesOnlyForExactSqlTypes() throws Exception {
        List<String> calls = new ArrayList<>();
        PreparedStatement statement = intercept(PreparedStatement.class, null, (target, method, args) -> {
            calls.add(method.getName());
            return null;
        });
        JdbcBindings bindings = new JdbcBindings(new int[]{Types.BOOLEAN, Types.VARBINARY, Types.BIT,
                Types.BINARY, Types.BOOLEAN, Types.VARBINARY});
        bindings.bind(statement, new Object[]{false, new byte[0], true, new byte[]{1}, "Y", null}, null);
        assertEquals(Arrays.asList("setBoolean", "setBytes", "setObject", "setObject", "setObject", "setNull"), calls);
    }

    @Test void fullAndPartialBatches() throws Exception {
        List<Integer> sizes = new ArrayList<>();
        Connection wrapped = onBatch((s, m, args) -> {
            int[] result = (int[]) m.invoke(s, args);
            sizes.add(result.length);
            Arrays.fill(result, Statement.SUCCESS_NO_INFO);
            return result;
        });
        WriteResult result = executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> false);
        assertEquals(Arrays.asList(2, 1), sizes);
        assertEquals(3, result.committed);
        assertTrue(db.getAutoCommit());
        assertEquals(3, count());
    }

    @Test void typedRoundTripAndLiteralText() throws Exception {
        try (Statement s = db.createStatement()) {
            s.execute("CREATE TABLE \"order details\" (D DATE, AMT DECIMAL(18,4), T TIMESTAMP, TXT VARCHAR, B VARBINARY)");
        }
        String literal = "O'Brien ?; --";
        BigDecimal amount = new BigDecimal("123456789.0123");
        LocalDate day = LocalDate.of(2024, 2, 29);
        LocalDateTime time = day.atTime(11, 15, 23, 123000000);
        byte[] bytes = {1, 2, 3};
        WritePlan target = new WritePlan("PUBLIC", "order details", Arrays.asList(
                new WritePlan.Column(2, "D"), new WritePlan.Column(1, "AMT"), new WritePlan.Column(3, "T"),
                new WritePlan.Column(0, "TXT"), new WritePlan.Column(4, "B")), WRITER_MANAGED);
        JdbcBatchWriter writer = new JdbcBatchWriter(db, 2, Types.DATE, Types.DECIMAL, Types.TIMESTAMP,
                Types.VARCHAR, Types.VARBINARY);
        new WriteExecutor(writer).execute(target, Arrays.asList(
                new Object[]{literal, amount, day, time, bytes}, new Object[5]), () -> false);
        try (Statement s = db.createStatement();
             ResultSet r = s.executeQuery("SELECT * FROM \"order details\" ORDER BY D NULLS LAST")) {
            assertTrue(r.next());
            assertEquals(day, r.getDate(1).toLocalDate());
            assertEquals(amount, r.getBigDecimal(2));
            assertEquals(time, r.getTimestamp(3).toLocalDateTime());
            assertEquals(literal, r.getString(4));
            assertArrayEquals(bytes, r.getBytes(5));
            assertTrue(r.next());
            for (int i = 1; i <= 5; i++) assertNull(r.getObject(i));
        }
    }

    @Test void duplicateInLastBatchRollsBackFirstBatch() throws Exception {
        rows.get(2)[0] = 1;
        WriteFailure failure = assertThrows(WriteFailure.class,
                () -> executor(db).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertEquals(3, failure.result.rolledBack);
        assertEquals(0, count());
        assertTrue(db.getAutoCommit());
    }

    @Test void cancellationAfterFirstFlush() throws Exception {
        AtomicInteger batches = new AtomicInteger();
        Connection wrapped = onBatch((s, m, a) -> {
            batches.incrementAndGet();
            return m.invoke(s, a);
        });
        WriteFailure e = assertThrows(WriteFailure.class,
                () -> executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> batches.get() > 0));
        assertEquals(WriteFailure.Reason.CANCELLED, e.reason);
        assertEquals(2, e.result.rolledBack);
        assertEquals(1, e.result.unsent);
        assertEquals(0, count());
    }

    @Test void externalOwnerDecidesRollback() throws Exception {
        db.setAutoCommit(false);
        WriteResult result = executor(db).execute(plan(CALLER_MANAGED), rows, () -> false);
        assertEquals(3, result.pending);
        assertEquals(3, count());
        assertFalse(db.getAutoCommit());
        db.rollback();
        assertEquals(0, count());
    }

    @Test void externalErrorPreservesTransaction() throws Exception {
        db.setAutoCommit(false);
        rows.get(2)[0] = 1;
        WriteFailure e = assertThrows(WriteFailure.class,
                () -> executor(db).execute(plan(CALLER_MANAGED), rows, () -> false));
        assertEquals(2, e.result.pending);
        assertEquals(1, e.result.unknown);
        assertEquals(2, count());
        db.rollback();
        assertEquals(0, count());
    }

    @Test void refusesWrongTransactionOwner() throws Exception {
        assertThrows(WriteFailure.class, () -> executor(db).execute(plan(CALLER_MANAGED), rows, () -> false));
        db.setAutoCommit(false);
        assertThrows(WriteFailure.class, () -> executor(db).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertFalse(db.getAutoCommit());
        assertEquals(0, count());
    }

    @Test void lostCommitResponseRemainsUnknown() throws Exception {
        Connection wrapped = intercept(Connection.class, db, (target, m, a) -> {
            Object result = m.invoke(target, a);
            if (m.getName().equals("commit")) throw new SQLException("Lost response");
            return result;
        });
        WriteFailure e = assertThrows(WriteFailure.class,
                () -> executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertEquals(WriteFailure.Reason.COMMIT, e.reason);
        assertEquals(3, e.result.unknown);
        assertEquals(3, count());
    }

    @Test void rollbackFailureNeverEnablesAutoCommit() throws Exception {
        rows.get(2)[0] = 1;
        Connection wrapped = intercept(Connection.class, db, (target, m, a) -> {
            if (m.getName().equals("rollback")) throw new SQLException("Rollback unavailable");
            return m.invoke(target, a);
        });
        WriteFailure e = assertThrows(WriteFailure.class,
                () -> executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertEquals(3, e.result.unknown);
        assertFalse(db.getAutoCommit());
        db.rollback();
        assertEquals(0, count());
    }

    @Test void failedUpdateCountCannotCommit() throws Exception {
        Connection wrapped = onBatch((s, m, a) -> {
            m.invoke(s, a);
            return new int[]{1, Statement.EXECUTE_FAILED};
        });
        assertThrows(WriteFailure.class, () -> executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertEquals(0, count());
    }

    @Test void rejectsBadConfigurationAndUnsafeIdentifiers() {
        assertThrows(IllegalArgumentException.class, () -> new JdbcBatchWriter(db, 0, Types.INTEGER));
        assertFalse(new JdbcBatchWriter(db, 2, Types.INTEGER).supports(plan(WRITER_MANAGED)));
        WritePlan bad = new WritePlan(null, "X\"; SELECT 1", plan(WRITER_MANAGED).columns, WRITER_MANAGED);
        assertThrows(IllegalArgumentException.class, () -> InsertSql.build(bad, "\""));
        assertThrows(IllegalArgumentException.class, () -> InsertSql.build(bad, " "));
    }

    @Test void cancellationBeforeCommitRevertsAllBatches() throws Exception {
        AtomicInteger batches = new AtomicInteger();
        Connection wrapped = onBatch((s, m, a) -> {
            batches.incrementAndGet();
            return m.invoke(s, a);
        });
        WriteFailure e = assertThrows(WriteFailure.class,
                () -> executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> batches.get() == 2));
        assertEquals(WriteFailure.Reason.CANCELLED, e.reason);
        assertEquals(3, e.result.rolledBack);
        assertEquals(0, count());
    }

    @Test void parameterConversionFailureRollsBackPreviousBatch() throws Exception {
        JdbcBatchWriter writer = new JdbcBatchWriter(db, 2, Types.INTEGER, Types.VARCHAR);
        writer.setParameterBinder((statement, index, value) -> {
            if (index == 1) return false;
            if ("C".equals(value)) throw new SQLException("Conversion failed");
            statement.setString(index, (String)value);
            return true;
        });
        WriteFailure failure = assertThrows(WriteFailure.class, () ->
                new WriteExecutor(writer).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertEquals(2, failure.result.rolledBack);
        assertEquals(0, count());
        assertTrue(db.getAutoCommit());
    }

    @Test void failedRestoreKeepsConfirmedCount() throws Exception {
        Connection wrapped = intercept(Connection.class, db, (target, m, a) -> {
            if (m.getName().equals("setAutoCommit") && Boolean.TRUE.equals(a[0]))
                throw new SQLException("Cannot restore");
            return m.invoke(target, a);
        });
        WriteFailure e = assertThrows(WriteFailure.class,
                () -> executor(wrapped).execute(plan(WRITER_MANAGED), rows, () -> false));
        assertEquals(3, e.result.committed);
        assertEquals(0, e.result.unknown);
        assertEquals(3, count());
    }
}
