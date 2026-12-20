package ferron.database.jdbc;

import java.math.BigDecimal;
import java.sql.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/** SQL types follow the target columns, including for null values. */
final class JdbcBindings {
    private final int[] types;

    JdbcBindings(int[] types) {
        this.types = types.clone();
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
            // Only bypass setObject when the setter has the same JDBC type.
            if (type == Types.INTEGER && value instanceof String
                    && bindInteger(statement, i + 1, (String)value)) continue;
            if (type == Types.VARCHAR && value instanceof String) {
                statement.setString(i + 1, (String)value);
                continue;
            }
            if (type == Types.INTEGER && value instanceof Integer) {
                statement.setInt(i + 1, (Integer)value);
                continue;
            }
            if (type == Types.BIGINT && value instanceof Long) {
                statement.setLong(i + 1, (Long)value);
                continue;
            }
            if (type == Types.DOUBLE && value instanceof Double) {
                statement.setDouble(i + 1, (Double)value);
                continue;
            }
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
            // The three-argument setObject can imply scale zero on some drivers.
            if (value instanceof BigDecimal && (type == Types.DECIMAL || type == Types.NUMERIC))
                statement.setBigDecimal(i + 1, (BigDecimal) value);
            else
                statement.setObject(i + 1, value, type);
        }
    }
}
