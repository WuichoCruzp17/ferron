package ferron.pentaho.output;

import java.util.Arrays;

public final class JdbcRowsTest {
    public static void main(String[] args) {
        if (JdbcRows.contiguousOffset(new int[]{0,1},0) != 0
                || JdbcRows.contiguousOffset(new int[]{1,2},0) != 1
                || JdbcRows.contiguousOffset(new int[]{0,1},1) != -1
                || JdbcRows.contiguousOffset(new int[]{1,0},0) != -1
                || JdbcRows.contiguousOffset(new int[]{0,2},0) != -1
                || JdbcRows.contiguousOffset(new int[]{0,0},0) != -1)
            throw new AssertionError("Unsafe range selection");
        JdbcRows rows = new JdbcRows(3);
        Object[] source = {"skip", 1L, null, "A", "unused"};
        rows.copyFrom(source, 1);
        source[1] = 2L;
        rows.copyFrom(source, 1);
        if (!Arrays.equals(rows.get(0), new Object[]{1L,null,"A"})
                || !Arrays.equals(rows.get(1), new Object[]{2L,null,"A"}))
            throw new AssertionError("Input array reused or range changed");
        rows.clear();
        Object[] first = rows.acquire();
        first[0] = "value";
        first[1] = new byte[1024];
        Object[] second = rows.acquire();
        second[2] = 123L;
        if (first == second || rows.get(0) != first || rows.get(1) != second)
            throw new AssertionError("Slots cannot alias");
        rows.clear();
        if (!rows.isEmpty() || !Arrays.equals(first,new Object[3]) || second[2] != null)
            throw new AssertionError("Retained previous values");
        if (rows.acquire() != first || rows.size()!=1 || rows.iterator().next()!=first)
            throw new AssertionError("Partial batch");
        try { rows.get(1); throw new AssertionError("Stale row visible"); }
        catch (IndexOutOfBoundsException expected) { }
        rows.release();
        if (!rows.isEmpty() || rows.acquire()==first) throw new AssertionError("Slots retained");
        System.out.println("JDBC row reuse passed");
    }
}
