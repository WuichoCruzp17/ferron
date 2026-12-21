package ferron.database.jdbc;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** SQL types follow the target columns, including for null values. */
final class JdbcBindings {
    private final int[] types;
    private final JdbcBatchWriter.ParameterBinder[] setters;

    JdbcBindings(int[] types) {
        this.types = types.clone();
        setters = new JdbcBatchWriter.ParameterBinder[types.length];
        for (int i = 0; i < types.length; i++) setters[i] = prepare(types[i]);
    }

    // The SQL type is stable for the writer. Runtime values can still differ between rows.
    private static JdbcBatchWriter.ParameterBinder prepare(int type) {
        switch (type) {
            case Types.INTEGER:
                return (s, p, v) -> {
                    if (v instanceof String) return bindInteger(s, p, (String)v);
                    if (!(v instanceof Integer)) return false;
                    s.setInt(p, (Integer)v);
                    return true;
                };
            case Types.VARCHAR:
                return (s, p, v) -> {
                    if (!(v instanceof String)) return false;
                    s.setString(p, (String)v);
                    return true;
                };
            case Types.BIGINT:
                return (s, p, v) -> {
                    if (!(v instanceof Long)) return false;
                    s.setLong(p, (Long)v);
                    return true;
                };
            case Types.DOUBLE:
                return (s, p, v) -> {
                    if (!(v instanceof Double)) return false;
                    s.setDouble(p, (Double)v);
                    return true;
                };
            case Types.BOOLEAN:
                return (s, p, v) -> {
                    if (!(v instanceof Boolean)) return false;
                    s.setBoolean(p, (Boolean)v);
                    return true;
                };
            case Types.VARBINARY:
                return (s, p, v) -> {
                    if (!(v instanceof byte[])) return false;
                    s.setBytes(p, (byte[])v);
                    return true;
                };
            case Types.NUMERIC:
            case Types.DECIMAL:
                return (s, p, v) -> {
                    if (!(v instanceof BigDecimal)) return false;
                    // setObject with a target type may imply scale zero.
                    s.setBigDecimal(p, (BigDecimal)v);
                    return true;
                };
            default: return null;
        }
    }

    // Fast path only for canonical ASCII integers. Leave formatting and overflow to the driver.
    private static boolean bindInteger(PreparedStatement statement, int parameter, String text) throws SQLException {
        int length = text.length();
        if (length == 0 || length > 11) return false;
        boolean negative = text.charAt(0) == '-';
        int start = negative ? 1 : 0;
        if (start == length || (text.charAt(start) == '0' && length != 1)) return false;
        long number = 0;
        for (int i = start; i < length; i++) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9) return false;
            number = number * 10 + digit;
        }
        if (negative) number = -number;
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) return false;
        statement.setInt(parameter, (int)number);
        return true;
    }

    int width() { return types.length; }

    void bind(PreparedStatement statement, Object[] row, JdbcBatchWriter.ParameterBinder binder) throws SQLException {
        bind(statement, row, binder, null);
    }

    void bind(PreparedStatement statement, Object[] row, JdbcBatchWriter.ParameterBinder binder, int[] order) throws SQLException {
        if (row.length != types.length) throw new IllegalArgumentException("Unexpected row width");
        for (int i = 0; i < (order == null ? types.length : order.length); i++) {
            int index = order == null ? i : order[i];
            Object value = row[index];
            int type = types[index];
            if (value == null) {
                statement.setNull(i + 1, type);
                continue;
            }
            if (binder != null && binder.bind(statement, i + 1, value)) continue;
            JdbcBatchWriter.ParameterBinder setter = setters[index];
            if (setter != null && setter.bind(statement, i + 1, value)) continue;
            bindFallback(statement, i + 1, value, type);
        }
    }

    private static void bindFallback(PreparedStatement statement, int parameter, Object value, int type)
            throws SQLException {
        if (value instanceof LocalDate) value = Date.valueOf((LocalDate) value);
        else if (value instanceof LocalDateTime) value = Timestamp.valueOf((LocalDateTime) value);
        else if (value instanceof LocalTime) value = Time.valueOf((LocalTime) value);
        else if (value instanceof java.util.Date) {
            long millis = ((java.util.Date) value).getTime();
            if (type == Types.DATE) value = new Date(millis);
            else if (type == Types.TIME) value = new Time(millis);
            else if (type == Types.TIMESTAMP && !(value instanceof Timestamp))
                value = new Timestamp(millis);
        }
        statement.setObject(parameter, value, type);
    }
}
