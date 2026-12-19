package ferron.database.adapters.local;

import ferron.database.core.WritePlan;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class LoadDataTest {
    @Test void escapesControlsAndNulls() throws Exception {
        Object[] row = {"a\tb\n\r\0\\N\u001a",null,"",true,false,"\u6771"};
        assertEquals("a\\tb\\n\\r\\0\\\\N\\Z\t\\N\t\t1\t0\t\u6771\n",
                StandardCharsets.UTF_8.decode(LoadData.encode(Collections.singletonList(row),6,()->false)).toString());
    }
    @Test void rejectsLossyEncodingAndCancellation() {
        List<Object[]> rows = Collections.singletonList(new Object[]{"\ud800"});
        assertThrows(CharacterCodingException.class, () -> LoadData.encode(rows,1,()->false));
        assertThrows(CancellationException.class, () -> LoadData.encode(rows,1,()->true));
        assertFalse(LoadData.supported(java.sql.Types.BLOB));
    }
    @Test void quotesNames() {
        WritePlan p = new WritePlan("a","t`x", Collections.singletonList(new WritePlan.Column(0,"select")),
                WritePlan.Transaction.WRITER_MANAGED);
        assertTrue(LoadData.sql(p).endsWith("`a`.`t``x` CHARACTER SET utf8mb4 (`select`)"));
    }
}
