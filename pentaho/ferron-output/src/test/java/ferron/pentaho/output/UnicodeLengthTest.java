package ferron.pentaho.output;

import java.sql.*;
import java.util.*;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.core.row.value.ValueMetaString;

/** Use only with the disposable servers in unicode_lengths.py or a session-local # table. */
public final class UnicodeLengthTest {
    private static final String EMOJI = "\uD83D\uDE00";

    private static void compare(Connection db, String table, String name, TextLimit.Unit unit,
                                String exact, String tooLong) throws Exception {
        DestinationColumn column = Destination.columns(db, null, table).get(name);
        TextLimit[] rules = TextLimits.resolve(db, null, table, new DestinationColumn[]{column});
        if (rules[0] == null || rules[0].unit != unit) throw new AssertionError("Unit mismatch " + name);
        LengthValidator validator = LengthValidator.prepare(Collections.singleton(name), new String[]{name}, rules,
                new int[]{0}, new ValueMetaInterface[]{new ValueMetaString("source")});
        for (String value : new String[]{exact, tooLong}) {
            LengthValidator.Failure failure = validator.firstFailure(new Object[]{value});
            if ((failure != null) != value.equals(tooLong)) throw new AssertionError("Validation mismatch " + name);
            try (PreparedStatement insert = db.prepareStatement("INSERT INTO " + table + " (" + name + ") VALUES (?)")) {
                insert.setString(1, value);
                try {
                    insert.executeUpdate();
                    if (failure != null) throw new AssertionError("Unexpected insert " + name);
                } catch (SQLException e) {
                    if (failure == null || !("22001".equals(e.getSQLState()) || e.getErrorCode()==1406
                            || e.getErrorCode()==90005 || e.getErrorCode()==2628 || e.getErrorCode()==8152)) throw e;
                }
            }
        }
        try (Statement s = db.createStatement();
             ResultSet r = s.executeQuery("SELECT " + name + " FROM " + table + " WHERE " + name + " IS NOT NULL")) {
            if (!r.next() || !exact.equals(r.getString(1)) || r.next()) throw new AssertionError("Encoding mismatch " + name);
        }
        System.out.println("PASS " + name + " " + unit);
    }

    public static void main(String[] args) throws Exception {
        String engine = args[0], port = System.getenv("MATRIX_PORT"), marker = System.getenv("MATRIX_MARKER");
        boolean ms = engine.equals("sqlserver"), pg = engine.equals("postgres"), h2 = engine.equals("h2");
        boolean embedded = h2 || engine.equals("hsqldb") || engine.equals("derby");
        boolean mysql = engine.equals("mysql") || engine.equals("mariadb");
        if (!marker.matches("m[a-f0-9]{16}") || (!ms && !embedded && !port.matches("[0-9]{4,5}")))
            throw new IllegalArgumentException();
        String url;
        if (ms) url = "jdbc:sqlserver://localhost:1433;databaseName=tempdb;integratedSecurity=true;"
                + "encrypt=true;trustServerCertificate=true;loginTimeout=5";
        else if (h2) url = "jdbc:h2:mem:" + marker;
        else if (engine.equals("derby")) url = "jdbc:derby:memory:"+marker+";create=true";
        else if (engine.equals("hsqldb")) url = "jdbc:hsqldb:mem:"+marker;
        else if (pg) url = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        else if (mysql) url = "jdbc:" + engine + "://127.0.0.1:" + port + "/" + marker;
        else throw new IllegalArgumentException();
        try (Connection db = ms || embedded ? DriverManager.getConnection(url)
                : DriverManager.getConnection(url, marker, System.getenv("MATRIX_PASSWORD"));
             Statement s = db.createStatement()) {
            System.out.println(db.getMetaData().getDatabaseProductName()+" "+db.getMetaData().getDatabaseProductVersion());
            if (ms) {
                if (!"tempdb".equalsIgnoreCase(db.getCatalog())) throw new AssertionError();
                s.execute("CREATE TABLE #Widths (N nvarchar(2), V varchar(4) COLLATE Latin1_General_100_CI_AS_SC_UTF8, U nvarchar(max), L varchar(2) COLLATE Latin1_General_100_CI_AS)");
                DestinationColumn unlimited = Destination.columns(db, null, "#Widths").get("U");
                if (TextLimits.resolve(db, null, "#Widths", new DestinationColumn[]{unlimited})[0] != null)
                    throw new AssertionError("Unexpected MAX limit");
                compare(db,"#Widths","L",TextLimit.Unit.CP1252_BYTES,"\u00e9a","\u00e9ab");
                compare(db,"#Widths","N",TextLimit.Unit.UTF16_UNITS,EMOJI,EMOJI+"a");
                compare(db,"#Widths","V",TextLimit.Unit.UTF8_BYTES,EMOJI,"\u6771\u00e9");
                return;
            }
            if (pg) try (ResultSet r=s.executeQuery("SHOW cluster_name")) {
                if (!r.next() || !marker.equals(r.getString(1))) throw new AssertionError();
            }
            if (mysql && !marker.equals(db.getCatalog())) throw new AssertionError();
            String table = embedded ? "WIDTHS" : "widths";
            s.execute("CREATE TABLE " + table + " (v varchar(2))" + (mysql ? " CHARACTER SET utf8mb4" : ""));
            compare(db, table, embedded ? "V" : "v", embedded ? TextLimit.Unit.UTF16_UNITS : TextLimit.Unit.CODE_POINTS,
                    embedded ? EMOJI : EMOJI+"\u00e9", embedded ? EMOJI+"a" : EMOJI+"\u00e9\u6771");
        }
    }
}
