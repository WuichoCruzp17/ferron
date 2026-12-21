package ferron.pentaho.output;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.RandomAccess;

/** One synchronous JDBC step. Only the active prefix is visible to the writer. */
final class JdbcRows extends AbstractList<Object[]> implements RandomAccess {
    private final ArrayList<Object[]> slots = new ArrayList<>();
    private final int width;
    private int used;

    JdbcRows(int width) { this.width = width; }

    // Only normal storage can be copied without a PDI conversion.
    static int contiguousOffset(int[] indexes, int decodedFields) {
        if (decodedFields != 0 || indexes.length == 0) return -1;
        int offset = indexes[0];
        for (int i = 1; i < indexes.length; i++)
            if (indexes[i] != offset + i) return -1;
        return offset;
    }

    void copyFrom(Object[] row, int offset) {
        // Snapshot the mapped range even when the producer reuses its row array.
        System.arraycopy(row, offset, acquire(), 0, width);
    }

    Object[] acquire() {
        if (used == slots.size()) slots.add(new Object[width]);
        modCount++;
        return slots.get(used++);
    }

    @Override public int size() { return used; }

    @Override public Object[] get(int index) {
        if (index < 0 || index >= used) throw new IndexOutOfBoundsException();
        return slots.get(index);
    }

    @Override public void clear() {
        // Do not retain strings, binary fields or other values between batches.
        for (int i = 0; i < used; i++) Arrays.fill(slots.get(i), null);
        used = 0;
        modCount++;
    }

    void release() {
        slots.clear();
        used = 0;
        modCount++;
    }
}
