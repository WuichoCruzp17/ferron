package ferron.database.adapters.postgresql;

import java.sql.Types;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import static java.nio.charset.StandardCharsets.UTF_8;

final class CopyCsv {
    private CopyCsv() {}

    static boolean supported(int type) {
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
            case Types.NUMERIC: case Types.DECIMAL: case Types.DATE:
            case Types.BOOLEAN: return true;
            default: return false;
        }
    }

    static byte[] encode(List<Object[]> rows, int[] types, BooleanSupplier cancelled) {
        StringBuilder csv = new StringBuilder();
        for (Object[] row : rows) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            append(csv, row, types);
        }
        return csv.toString().getBytes(UTF_8);
    }

    static void append(StringBuilder csv, Object[] row, int[] types) {
        if (row.length != types.length) throw new IllegalArgumentException("Wrong COPY width");
        for (int i = 0; i < types.length; i++) {
            if (i != 0) csv.append(',');
            Object value = row[i];
            if (value == null) continue;
            if (types[i] == Types.DATE && value instanceof java.util.Date)
                value = new java.sql.Date(((java.util.Date)value).getTime()).toLocalDate();
            String s = value.toString();
            csv.append('"');
            int start = 0;
            for (int q = s.indexOf('"'); q >= 0; q = s.indexOf('"', start)) {
                csv.append(s, start, q + 1).append('"');
                start = q + 1;
            }
            csv.append(s, start, s.length()).append('"');
        }
        csv.append('\n');
    }
}
