package ferron.pentaho.output;

import java.sql.*;

public final class PanFixture {
    public static void main(String[] args) throws Exception {
        try (Connection db = DriverManager.getConnection("jdbc:h2:./pan-test", "sa", "");
             Statement s = db.createStatement()) {
            if ("prepare".equals(args[0])) {
                s.execute("CREATE TABLE ITEMS(ID INTEGER PRIMARY KEY, LABEL VARCHAR(100))");
                s.execute("INSERT INTO ITEMS VALUES (1, 'old')");
                return;
            }
            try (ResultSet r = s.executeQuery("SELECT ID,LABEL FROM ITEMS ORDER BY ID")) {
                int id = 0;
                for (String label : new String[]{"A", "Lin, Ana", "C"})
                    if (!r.next() || r.getInt(1) != ++id || !label.equals(r.getString(2)))
                        throw new AssertionError("Pan UPSERT data mismatch");
                if (r.next()) throw new AssertionError("Unexpected rows");
            }
        }
        System.out.println("Pan UPSERT passed");
    }
}
