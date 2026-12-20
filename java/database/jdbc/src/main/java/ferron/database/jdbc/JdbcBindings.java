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
