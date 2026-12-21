package ferron.database.adapters.postgresql;

import java.nio.ByteBuffer;
import java.sql.Types;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BinaryCopyTest {
    @Test void fieldsAreLengthPrefixedAndBigEndian() throws Exception {
        BinaryCopy csv = new BinaryCopy(new int[]{Types.INTEGER, Types.SMALLINT, Types.BIGINT,
                Types.DATE, Types.BOOLEAN, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR});
        csv.header();
        csv.row(new Object[]{-7, 123, Long.MAX_VALUE, LocalDate.of(1999,12,31), true, null, "", "\u6771"});
        csv.trailer();
        ByteBuffer in = ByteBuffer.wrap(csv.toByteArray());
        byte[] signature = new byte[11];
        in.get(signature);
        assertArrayEquals(new byte[]{80,71,67,79,80,89,10,-1,13,10,0}, signature);
        assertEquals(0L,in.getLong());
        assertEquals(8,in.getShort());
        assertEquals(4,in.getInt());
        assertEquals(-7,in.getInt());
        assertEquals(2,in.getInt());
        assertEquals(123,in.getShort());
        assertEquals(8,in.getInt());
        assertEquals(Long.MAX_VALUE,in.getLong());
        assertEquals(4,in.getInt());
        assertEquals(-1,in.getInt());
        assertEquals(1,in.getInt());
        assertEquals(1,in.get());
        assertEquals(-1,in.getInt());
        assertEquals(0,in.getInt());
        assertEquals(3,in.getInt());
        assertEquals(0xe69db1, (in.get() & 255) << 16 | (in.getShort() & 65535));
        assertEquals(-1,in.getShort());
        assertFalse(in.hasRemaining());
    }

    @Test void rejectsUnsupportedOrLossyConversions() {
        assertThrows(IllegalArgumentException.class, () -> new BinaryCopy(new int[]{Types.DECIMAL}));
        assertThrows(NumberFormatException.class, () -> new BinaryCopy(new int[]{Types.INTEGER})
                .row(new Object[]{Long.MAX_VALUE}));
        assertThrows(IllegalArgumentException.class, () -> new BinaryCopy(new int[]{Types.BOOLEAN})
                .row(new Object[]{"maybe"}));
        assertThrows(java.nio.charset.MalformedInputException.class, () ->
                new BinaryCopy(new int[]{Types.VARCHAR}).row(new Object[]{"\ud800"}));
    }
}
