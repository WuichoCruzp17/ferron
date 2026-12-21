package ferron.pentaho.output;

import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.util.Locale;
import java.util.Objects;
import java.util.OptionalInt;

/** Immutable JDBC metadata. A reported width is not a byte or Unicode validation policy. */
final class DestinationColumn {
    final String name, typeName;
    final int type, precision, scale, nullable;

    DestinationColumn(String name, String typeName, int type, int precision, int scale, int nullable) {
        this.name = Objects.requireNonNull(name);
        this.typeName = Objects.toString(typeName, "");
        this.type = type;
        this.precision = precision;
        this.scale = scale;
        this.nullable = nullable;
    }

    static DestinationColumn read(ResultSetMetaData md, int i) throws SQLException {
        String name = md.getColumnName(i);
        int type = md.getColumnType(i);
        String typeName = "";
        int precision = 0, scale = 0, nullable = ResultSetMetaData.columnNullableUnknown;
        try { typeName = md.getColumnTypeName(i); }
        catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
        try { precision = md.getPrecision(i); }
        catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
        try { scale = md.getScale(i); }
        catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
        try { nullable = md.isNullable(i); }
        catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) { }
        return new DestinationColumn(name, typeName, type, precision, scale, nullable);
    }

    OptionalInt textLength() {
        if (precision <= 0 || precision == Integer.MAX_VALUE) return OptionalInt.empty();
        if (type != Types.CHAR && type != Types.VARCHAR && type != Types.NCHAR && type != Types.NVARCHAR)
            return OptionalInt.empty();
        // Drivers may report TEXT and unlimited types as VARCHAR with a synthetic precision.
        switch (typeName.trim().toUpperCase(Locale.ROOT)) {
            case "CHAR": case "CHARACTER": case "BPCHAR": case "NCHAR": case "NATIONAL CHARACTER":
            case "VARCHAR": case "VARCHAR2": case "NVARCHAR": case "NVARCHAR2":
            case "CHARACTER VARYING": case "NATIONAL CHARACTER VARYING":
                return OptionalInt.of(precision);
            default: return OptionalInt.empty();
        }
    }
}
