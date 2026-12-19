package ferron.database.adapters.mariadb;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MariaLoadTest {
    @Test void optionalDriverDoesNotMatchPlainJdbc() {
        assertFalse(new MariaLoad().api().isAssignableFrom(java.sql.Connection.class));
    }
}
