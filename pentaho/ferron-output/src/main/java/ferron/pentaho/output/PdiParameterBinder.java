package ferron.pentaho.output;

import java.math.BigDecimal;
import org.pentaho.di.core.row.value.*;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.exception.KettleDatabaseException;
import org.pentaho.di.core.row.ValueMetaInterface;
import static org.pentaho.di.core.row.ValueMetaInterface.*;
import ferron.database.jdbc.JdbcBatchWriter;

/** Input rows have already been decoded from PDI lazy/indexed storage. */
final class PdiParameterBinder implements JdbcBatchWriter.ParameterBinder {
    private final JdbcBatchWriter.ParameterBinder[] parameters;

    PdiParameterBinder(DatabaseMeta database, ValueMetaInterface[] sources, int[] types) {
        if (sources.length != types.length) throw new IllegalArgumentException("Inconsistent field mapping");
        parameters = new JdbcBatchWriter.ParameterBinder[types.length];
        for (int i = 0; i < types.length; i++) {
            if (compatible(sources[i].getType(), types[i]))
                parameters[i] = prepare(database, sources[i], types[i]);
        }
    }

    private static JdbcBatchWriter.ParameterBinder prepare(DatabaseMeta database, ValueMetaInterface source, int target) {
        ValueMetaInterface field = (ValueMetaInterface)source.clone();
        field.setStorageType(STORAGE_TYPE_NORMAL);
        JdbcBatchWriter.ParameterBinder nativeBinding = (statement, parameter, value) -> {
            try {
                field.setPreparedStatementValue(database, statement, parameter, value);
                return true;
            } catch (KettleDatabaseException e) {
                throw new SQLException("PDI parameter conversion failed at position " + parameter, e);
            }
        };
        // Returning false delegates to the exact typed setter prepared by JdbcBindings.
        // Preserve PDI handling for custom metadata and noncanonical runtime values.
        Class<?> kind = field.getClass();
        if (kind == ValueMetaString.class && target == Types.VARCHAR
                && field.getTrimType() == TRIM_TYPE_NONE && !field.isOutputPaddingEnabled()
                && field.getLength() <= database.getMaxTextFieldLength())
            return (s, p, v) -> {
                if (v instanceof String && !((String)v).isEmpty()) {
                    s.setString(p, (String)v);
                    return true;
                }
                return nativeBinding.bind(s, p, v);
            };
        if (kind == ValueMetaBigNumber.class)
            return delegateExact(BigDecimal.class, nativeBinding);
        if (kind == ValueMetaBinary.class && target == Types.VARBINARY)
            return delegateExact(byte[].class, nativeBinding);
        if (kind == ValueMetaBoolean.class && target == Types.BOOLEAN && database.supportsBooleanDataType())
            return delegateExact(Boolean.class, nativeBinding);
        if (kind == ValueMetaInteger.class && database.supportsSetLong())
            return (s, p, v) -> {
                if (!(v instanceof Long)) return nativeBinding.bind(s, p, v);
                s.setLong(p, (Long)v);
                return true;
            };
        if (kind == ValueMetaNumber.class
                && !database.supportsFloatRoundingOnUpdate())
            return (s, p, v) -> {
                if (!(v instanceof Double)) return nativeBinding.bind(s, p, v);
                s.setDouble(p, (Double)v);
                return true;
            };
        return nativeBinding;
    }

    private static JdbcBatchWriter.ParameterBinder delegateExact(Class<?> expected,
            JdbcBatchWriter.ParameterBinder fallback) {
        return (s, p, v) -> !expected.isInstance(v) && fallback.bind(s, p, v);
    }

    private static boolean compatible(int source, int target) {
        switch (source) {
            case TYPE_STRING:
                return target == Types.VARCHAR || target == Types.CHAR || target == Types.LONGVARCHAR;
            case TYPE_INTEGER:
                return target == Types.BIGINT || target == Types.INTEGER || target == Types.SMALLINT
                        || target == Types.TINYINT;
            case TYPE_NUMBER:
                return target == Types.DOUBLE || target == Types.FLOAT || target == Types.REAL;
            case TYPE_BIGNUMBER:
                return target == Types.NUMERIC || target == Types.DECIMAL;
            case TYPE_DATE:
                return target == Types.DATE || target == Types.TIMESTAMP;
            case TYPE_TIMESTAMP:
                return target == Types.TIMESTAMP;
            case TYPE_BOOLEAN:
                return target == Types.BOOLEAN || target == Types.BIT || target == Types.CHAR || target == Types.VARCHAR;
            case TYPE_BINARY:
                return target == Types.BINARY || target == Types.VARBINARY || target == Types.LONGVARBINARY;
            default: return false;
        }
    }

    @Override public boolean bind(PreparedStatement statement, int parameter, Object value) throws SQLException {
        JdbcBatchWriter.ParameterBinder binding = parameters[parameter - 1];
        return binding != null && binding.bind(statement, parameter, value);
    }
}
