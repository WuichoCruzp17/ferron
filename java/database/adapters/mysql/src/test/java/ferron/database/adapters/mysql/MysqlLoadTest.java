package ferron.database.adapters.mysql;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MysqlLoadTest {
    @Test void optionalDriverDoesNotMatchPlainJdbc() {
        assertFalse(new MysqlLoad().api().isAssignableFrom(java.sql.Connection.class));
    }
}
