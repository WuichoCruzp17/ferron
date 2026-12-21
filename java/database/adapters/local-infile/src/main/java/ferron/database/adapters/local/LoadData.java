package ferron.database.adapters.local;

import ferron.database.core.WritePlan;
import java.nio.*;
import java.nio.charset.*;
import java.sql.Types;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

final class LoadData {
    private LoadData() {}

    static boolean supported(int type) {
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT: case Types.TINYINT:
            case Types.NUMERIC: case Types.DECIMAL: case Types.DATE: case Types.BOOLEAN:
                return true;
            default: return false;
        }
    }

    private static String quote(String name) { return "`" + name.replace("`","``") + "`"; }

    static String sql(WritePlan plan) {
        StringJoiner fields = new StringJoiner(",");
        for (WritePlan.Column col : plan.columns) fields.add(quote(col.target));
        return "LOAD DATA LOCAL INFILE 'ferron-stream' INTO TABLE " +
                (plan.schema == null ? "" : quote(plan.schema) + ".") + quote(plan.table) +
                " CHARACTER SET utf8mb4 (" + fields + ")";
    }

    // Default LOAD DATA text protocol: tab, LF, backslash escapes and unquoted \N.
    static ByteBuffer encode(List<Object[]> rows, int width, BooleanSupplier cancelled)
            throws CharacterCodingException {
        StringBuilder text = new StringBuilder();
        for (Object[] row : rows) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            if (row.length != width) throw new IllegalArgumentException("Unexpected row width");
            for (int i = 0; i < width; i++) {
                if (i != 0) text.append('\t');
                Object value = row[i];
                if (value == null) { text.append("\\N"); continue; }
                if (value instanceof Boolean) value = (Boolean)value ? "1" : "0";
                if (value instanceof java.util.Date)
                    value = new java.sql.Date(((java.util.Date)value).getTime()).toLocalDate();
                if (value instanceof byte[]) throw new IllegalArgumentException("Binary input unsupported");
                String s = value.toString();
                for (int j = 0; j < s.length(); j++) {
                    char ch = s.charAt(j);
                    switch (ch) {
                        case '\\': text.append("\\\\"); break;
                        case '\0': text.append("\\0"); break;
                        case '\t': text.append("\\t"); break;
                        case '\n': text.append("\\n"); break;
                        case '\r': text.append("\\r"); break;
                        case 26: text.append("\\Z"); break;
                        default: text.append(ch);
                    }
                }
            }
            text.append('\n');
        }
        return StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
    }
}
