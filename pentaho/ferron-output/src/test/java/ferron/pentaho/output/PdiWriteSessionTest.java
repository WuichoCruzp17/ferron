package ferron.pentaho.output;

import ferron.database.core.*;
import java.io.File;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.database.*;
import org.pentaho.di.core.database.map.DatabaseConnectionMap;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.repository.filerep.*;
import org.pentaho.di.trans.*;

public final class PdiWriteSessionTest {
    private static final String URL = "jdbc:h2:mem:bridge";
    private static final String REF = "${OUTPUT_NAME}";

    private static DatabaseMeta definition(String name, String driver) {
        DatabaseMeta meta = new DatabaseMeta(name, "GENERIC", "Native", "", "", "", "sa", "");
        meta.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_URL, "${OUTPUT_URL}");
        meta.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_DRIVER_CLASS, driver);
        return meta;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static int count(Connection c) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM ITEMS")) {
            r.next();
            return r.getInt(1);
        }
    }

    private static int sessions(Connection c) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS")) {
            r.next();
            return r.getInt(1);
        }
    }

    private static PdiWriteSession open(Trans t) throws Exception {
        return PdiWriteSession.open(t, t, null, REF, 2, Types.INTEGER);
    }

    private static WriteResult insert(PdiWriteSession session, int id) throws WriteFailure {
        WritePlan plan = new WritePlan(null, "ITEMS",
                Collections.singletonList(new WritePlan.Column(0, "ID")), session.transaction());
        return new WriteExecutor(session).execute(plan, Collections.singletonList(new Object[]{id}), () -> false);
    }

    private static void expectFailure(Trans t, String hint) throws Exception {
        try (PdiWriteSession ignored = open(t)) { throw new AssertionError("Unexpected connection"); }
        catch (KettleException expected) {
            check(expected.getMessage().contains(hint), expected.getMessage());
            check(!expected.getMessage().contains("jdbc:"), "URL exposed");
        }
    }

    public static class Server {
        public String getConstraint() { return "customer_pkey"; }
        public String getWhere() { return "COPY customer, l\u00ednea 19, columna id: secret"; }
    }

    public static class ServerError extends SQLException {
        public ServerError() { super("password=secret", "23505"); }
        public Server getServerErrorMessage() { return new Server(); }
    }

    private static void diagnostic() {
        WritePlan plan = new WritePlan("public", "customer", Collections.singletonList(
                new WritePlan.Column(0,"id")), WritePlan.Transaction.WRITER_MANAGED);
        SQLException outer = new SQLException("secret");
        outer.setNextException(new ServerError());
        String message = WriteDiagnostic.describe(new java.lang.reflect.InvocationTargetException(outer),
                "tyorm_test", plan);
        for (String part : new String[]{"database=tyorm_test", "schema=public", "table=customer",
                "SQLState=23505", "constraint=customer_pkey", "copyLine=19", "column=id"})
            check(message.contains(part), "Missing diagnostic " + part);
        check(!message.contains("secret"), "Sensitive row or credential in diagnostic");
    }

    private static void run(Path dir) throws Exception {
        diagnostic();
        KettleEnvironment.init();
        TransMeta meta = new TransMeta();
        meta.setName("Test output");
        DatabaseMeta local = definition("Local", "org.h2.Driver");
        meta.addDatabase(local);
        meta.addDatabase(definition("MissingDriver", "example.missing.UnknownDriver"));
        Trans t = new Trans(meta);
        t.setVariable("OUTPUT_URL", URL);
        t.setVariable("OUTPUT_NAME", "Absent");
        expectFailure(t, "not found");
        t.setVariable("OUTPUT_NAME", "MissingDriver");
        expectFailure(t, "example.missing.UnknownDriver");
        t.setVariable("OUTPUT_NAME", "Local");
        try (Connection observer = DriverManager.getConnection(URL, "sa", "");
             Statement sql = observer.createStatement()) {
            ParameterPlanTest.run(t, local, observer);
            sql.execute("CREATE TABLE ITEMS(ID INTEGER PRIMARY KEY)");
            sql.execute("CREATE SCHEMA S_1");
            sql.execute("CREATE SCHEMA SX1");
            sql.execute("CREATE TABLE SX1.WRONG(ID INTEGER)");
            sql.execute("CREATE TABLE S_1.\"order\"(\"select\" INTEGER)");
            check(Destination.tables(observer, "S_1").equals(Collections.singleton("order")), "Exact namespace");
            check(Destination.columns(observer, "S_1", "order").containsKey("select"), "Reserved identifiers");
            sql.execute("CREATE USER limited PASSWORD 'local'");
            sql.execute("GRANT INSERT ON ITEMS TO limited");
            try (Connection limited = DriverManager.getConnection(URL, "limited", "local")) {
                try {
                    Destination.columns(limited, "PUBLIC", "ITEMS");
                    throw new AssertionError("SELECT should be required");
                } catch (SQLException denied) {
                    check(denied.getErrorCode() == 90096, "Expected H2 insufficient privileges");
                }
            }
            int initial = sessions(observer);
            PdiWriteSession own = open(t);
            check(sessions(observer) == initial + 1, "Dedicated connection opened");
            try (PdiWriteSession session = own) {
                check(insert(session, 1).committed == 1, "Standalone commit");
                check(count(observer) == 1, "Visibility");
            }
            own.close();
            check(sessions(observer) == initial, "Dedicated connection released");
            try { insert(own, 2); throw new AssertionError("Closed session"); }
            catch (WriteFailure e) { check(e.result.unsent == 1, "Closed count"); }

            try (PdiWriteSession invalid = open(t)) {
                try { insert(invalid, 1); throw new AssertionError("Duplicate accepted"); }
                catch (WriteFailure e) { check(e.result.rolledBack == 1, "Duplicate rollback"); }
                try { insert(invalid, 9); throw new AssertionError("Reused failed session"); }
                catch (WriteFailure e) { check(e.result.unsent == 1, "Refuse failed session"); }
            }
            check(count(observer) == 1 && sessions(observer) == initial, "Release on write failure");

            Path repoDir = Files.createDirectory(dir.resolve("repo"));
            DatabaseMeta saved = definition("Stored", "org.h2.Driver");
            Files.write(repoDir.resolve("Stored.kdb"), saved.getXML().getBytes("UTF-8"));
            KettleFileRepository repo = new KettleFileRepository();
            KettleFileRepositoryMeta rm = new KettleFileRepositoryMeta();
            rm.setBaseDirectory(repoDir.toString() + File.separator);
            rm.setName("Test repository");
            repo.init(rm);
            t.setRepository(repo);
            t.setVariable("OUTPUT_NAME", "Stored");
            try (PdiWriteSession fromRepo = open(t)) {
                check(insert(fromRepo, 2).committed == 1 && count(observer) == 2, "File repository");
            }
            check(sessions(observer) == initial, "Repository connection released");
            t.setVariable("OUTPUT_NAME", "../Stored");
            expectFailure(t, "repository connection name");
            t.setVariable("OUTPUT_NAME", "Local");
            meta.setUsingUniqueConnections(true);
            t.setTransactionId("");
            expectFailure(t, "transaction ID");
            String group = "test-group";
            t.setTransactionId(group);
            t.setVariable("OUTPUT_NAME", "MissingDriver");
            int registrations = DatabaseConnectionMap.getInstance().getMap().size();
            expectFailure(t, "example.missing.UnknownDriver");
            check(DatabaseConnectionMap.getInstance().getMap().size() == registrations, "Failed registration");
            t.setVariable("OUTPUT_NAME", "Local");
            Database owner = new Database(t, local);
            owner.shareVariablesWith(t);
            owner.connect(group, null);
            try {
                try (PdiWriteSession shared = open(t)) {
                    check(insert(shared, 3).pending == 1, "Pending count");
                }
                Connection c = owner.getConnection();
                check(!c.isClosed() && !c.getAutoCommit(), "Preserve shared connection");
                check(count(c) == 3, "Pending row visible to transaction owner");
                c.rollback();
                check(count(observer) == 2, "PDI rollback");
                try (PdiWriteSession second = open(t)) {
                    check(insert(second, 4).pending == 1, "Shared transaction remains usable");
                }
                c.commit();
                check(count(observer) == 3, "PDI commit");
            } finally {
                DatabaseConnectionMap.getInstance().removeConnection(group, null, owner);
                owner.closeConnectionOnly();
            }
        }
        System.out.println("PDI connection bridge tests passed");
    }

    public static void main(String[] args) {
        try { run(Paths.get(args[0])); System.exit(0); }
        catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
    }
}
