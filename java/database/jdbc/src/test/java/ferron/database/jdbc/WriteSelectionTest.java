package ferron.database.jdbc;

import ferron.database.core.*;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static ferron.database.jdbc.WriteSelection.Mode.*;

class WriteSelectionTest {
    private Connection db;
    private final WritePlan plan = new WritePlan(null, "T",
            Collections.singletonList(new WritePlan.Column(0, "ID")), WritePlan.Transaction.WRITER_MANAGED);
    private final List<Object[]> rows = Collections.singletonList(new Object[]{1});
    private int attempts;

    @BeforeEach void init() throws SQLException {
        db = DriverManager.getConnection("jdbc:h2:mem:");
        try (Statement s = db.createStatement()) { s.execute("CREATE TABLE T(ID INT)"); }
    }
    @AfterEach void close() throws SQLException { db.close(); }

    private int count() throws SQLException {
        try (Statement s = db.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM T")) {
            r.next();
            return r.getInt(1);
        }
    }

    private interface NativeApi {}
    private final NativeApi api = new NativeApi() {};

    private static Object invoke(Object target, Method m, Object[] args) throws Throwable {
        try { return m.invoke(target, args); }
        catch (InvocationTargetException e) { throw e.getCause(); }
    }

    private Connection pool(boolean nativeApi, boolean batch) throws SQLException {
        DatabaseMetaData md = db.getMetaData();
        ClassLoader loader = getClass().getClassLoader();
        return (Connection)Proxy.newProxyInstance(loader, new Class<?>[]{Connection.class}, (p,m,a) -> {
            switch (m.getName()) {
                case "isWrapperFor": return nativeApi && a[0] == NativeApi.class;
                case "unwrap": if (nativeApi && a[0] == NativeApi.class) return api;
                    throw new SQLException("Not wrapped");
                case "getMetaData": return Proxy.newProxyInstance(loader, new Class<?>[]{DatabaseMetaData.class},
                        (x,method,args) -> method.getName().equals("supportsBatchUpdates")
                                ? batch : invoke(md, method, args));
                default: return invoke(db, m, a);
            }
        });
    }

    private final WriteSelection.BulkProvider<NativeApi> provider = new WriteSelection.BulkProvider<NativeApi>() {
        public Class<NativeApi> api() { return NativeApi.class; }
        public WriteStrategy probe(Connection owner, NativeApi handle, WritePlan p, int[] types, int size) {
            assertSame(api, handle);
            return new WriteStrategy() {
                public boolean supports(WritePlan candidate) { return types[0] == Types.INTEGER; }
                public WriteResult write(WritePlan candidate, List<Object[]> data,
                                         java.util.function.BooleanSupplier cancelled) throws WriteFailure {
                    attempts++;
                    new JdbcBatchWriter(owner, size, types).write(candidate, data, cancelled);
                    // Simulate a lost acknowledgement after a real commit.
                    throw new WriteFailure(WriteFailure.Reason.COMMIT, new WriteResult(0,0,0,1,0), null);
                }
            };
        }
    };

    private WriteSelection choose(Connection c, WriteSelection.Mode mode) throws SQLException {
        return WriteSelection.select(c, plan, new int[]{Types.INTEGER}, 2, mode,
                Collections.singletonList(provider));
    }

    @Test void noNativeApi() throws Exception {
        assertEquals(BATCH, choose(db, AUTO).mode);
        assertEquals(BATCH, choose(db, BATCH).mode);
        assertEquals(JDBC, choose(db, JDBC).mode);
        assertThrows(SQLFeatureNotSupportedException.class, () -> choose(db, BULK));
        assertEquals(0, count());
    }

    @Test void unwrappedApiAndExplicitModes() throws Exception {
        Connection c = pool(true, true);
        assertEquals(BULK, choose(c, AUTO).mode);
        assertEquals(BULK, choose(c, BULK).mode);
        assertEquals(BATCH, choose(c, BATCH).mode);
        assertEquals(JDBC, choose(c, JDBC).mode);
        assertEquals(BATCH, WriteSelection.select(c, plan, new int[]{Types.VARCHAR}, 2,
                AUTO, Collections.singletonList(provider)).mode);
        assertEquals(0, count());
    }

    @Test void individualStatementsWithoutBatchSupport() throws Exception {
        Connection c = pool(false, false);
        assertThrows(SQLFeatureNotSupportedException.class, () -> choose(c, BATCH));
        WriteSelection selected = choose(c, AUTO);
        assertEquals(JDBC, selected.mode);
        new WriteExecutor(selected.strategy).execute(plan, rows, () -> false);
        assertEquals(1, count());
        assertTrue(db.getAutoCommit());
    }

    @Test void failedAcknowledgementNeverRetries() throws Exception {
        WriteExecutor executor = new WriteExecutor(choose(pool(true, true), AUTO).strategy);
        assertThrows(WriteFailure.class, () -> executor.execute(plan, rows, () -> false));
        assertEquals(1, attempts);
        assertEquals(1, count());
    }

    @Test void incompatibleTransactionRejectedBeforeDml() throws Exception {
        db.setAutoCommit(false);
        for (WriteSelection.Mode mode : WriteSelection.Mode.values())
            assertThrows(SQLFeatureNotSupportedException.class, () -> choose(db, mode));
        assertEquals(0, count());
    }
}
