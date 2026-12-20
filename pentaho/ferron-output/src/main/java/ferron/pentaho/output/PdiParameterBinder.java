package ferron.pentaho.output;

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
    private final int[] direct;
    private final DatabaseMeta database;
    private final ValueMetaInterface[] fields;

    PdiParameterBinder(DatabaseMeta database, ValueMetaInterface[] sources, int[] types) {
        this.database = database;
        fields = new ValueMetaInterface[sources.length];
        direct = new int[sources.length];
        for (int i = 0; i < sources.length; i++) {
            if (!compatible(sources[i].getType(), types[i])) continue;
            fields[i] = (ValueMetaInterface)sources[i].clone();
            fields[i].setStorageType(STORAGE_TYPE_NORMAL);
            // Retain PDI conversion for custom metadata, streams, dates and rounding.
            ValueMetaInterface field = fields[i];
            Class<?> kind = field.getClass();
            if (kind == org.pentaho.di.core.row.value.ValueMetaInteger.class && database.supportsSetLong())
                direct[i] = TYPE_INTEGER;
            else if (kind == org.pentaho.di.core.row.value.ValueMetaNumber.class
                    && !database.supportsFloatRoundingOnUpdate())
                direct[i] = TYPE_NUMBER;
        }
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
        ValueMetaInterface field = fields[parameter - 1];
        if (field == null) return false;
        try {
            switch (direct[parameter - 1]) {
                case TYPE_INTEGER:
                    if (value instanceof Long) {
                        statement.setLong(parameter, (Long)value);
                        return true;
                    }
                    break;
                case TYPE_NUMBER:
                    if (value instanceof Double) {
                        statement.setDouble(parameter, (Double)value);
                        return true;
                    }
                    break;
                default: break;
            }
            field.setPreparedStatementValue(database, statement, parameter, value);
            return true;
        } catch (KettleDatabaseException e) {
            throw new SQLException("PDI parameter conversion failed at position " + parameter, e);
        }
    }
}
