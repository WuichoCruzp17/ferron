package ferron.database.jdbc;

import java.sql.SQLException;

/** Optional initialization inside the first write transaction. */
public interface BeforeFirstWrite {
    interface Action { void run() throws SQLException; }
    void beforeFirstWrite(Action action);
}
