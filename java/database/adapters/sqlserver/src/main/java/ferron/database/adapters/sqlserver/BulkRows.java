package ferron.database.adapters.sqlserver;

import ferron.database.core.WritePlan;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Forward-only ISQLServerBulkData projection over one mapped batch. */
final class BulkRows implements InvocationHandler {
    private final WritePlan plan;
    private final int[] types, precision, scale;
    private final List<Object[]> rows;
    private final BooleanSupplier cancelled;
    private final Set<Integer> ordinals = new LinkedHashSet<>();
    private int index = -1, consumed;
    private Object[] current;

    BulkRows(WritePlan plan,int[] types,int[] precision,int[] scale,List<Object[]> rows,BooleanSupplier cancelled) {
        this.plan=plan;
        this.types=types;
        this.precision=precision;
        this.scale=scale;
        this.rows=rows;
        this.cancelled=cancelled;
        for (int i=1; i<=types.length; i++) ordinals.add(i);
    }

    static boolean supported(int type) {
        switch (type) {
            case Types.INTEGER: case Types.BIGINT: case Types.SMALLINT: case Types.BIT:
            case Types.NVARCHAR: case Types.VARCHAR: case Types.DECIMAL: case Types.NUMERIC:
            case Types.DATE: case Types.VARBINARY: return true;
            default: return false;
        }
    }

    private Object convert(int i,Object v) throws SQLException {
        if (v==null) return null;
        switch (types[i]) {
            case Types.INTEGER: return Integer.valueOf(v.toString());
            case Types.BIGINT: return Long.valueOf(v.toString());
            case Types.SMALLINT: return Short.valueOf(v.toString());
            case Types.BIT:
                if (v instanceof Boolean) return v;
                if ("1".equals(v.toString()) || "true".equalsIgnoreCase(v.toString())) return true;
                if ("0".equals(v.toString()) || "false".equalsIgnoreCase(v.toString())) return false;
                break;
            case Types.DECIMAL: case Types.NUMERIC:
                BigDecimal decimal = new BigDecimal(v.toString()).setScale(scale[i],java.math.RoundingMode.UNNECESSARY);
                if (decimal.precision() <= precision[i]) return decimal;
                break;
            case Types.DATE:
                if (v instanceof java.util.Date) return new java.sql.Date(((java.util.Date)v).getTime());
                return java.sql.Date.valueOf(java.time.LocalDate.parse(v.toString()));
            case Types.VARBINARY:
                if (v instanceof byte[] && ((byte[])v).length<=precision[i]) return v;
                break;
            case Types.NVARCHAR: case Types.VARCHAR:
                if (!(v instanceof byte[]) && v.toString().length()<=precision[i]) return v.toString();
                break;
            default: break;
        }
        throw new SQLException("Invalid SQL Server value at position "+(i+1));
    }

    int read() { return consumed; }

    boolean next() throws SQLException {
        if (cancelled.getAsBoolean()) throw new SQLException("Bulk write cancelled");
        current=null;
        return ++index<rows.size();
    }

    Object[] row() throws SQLException {
        if (current!=null) return current;
        Object[] source=rows.get(index);
        if (source.length!=types.length) throw new SQLException("Invalid bulk row width");
        Object[] result=new Object[types.length];
        for (int i=0; i<types.length; i++) {
            try { result[i]=convert(i,source[i]); }
            catch (RuntimeException invalid) { throw new SQLException("Invalid SQL Server value at position "+(i+1)); }
        }
        consumed++;
        return current=result;
    }

    @Override public Object invoke(Object proxy,Method method,Object[] args) throws SQLException {
        int i = args!=null && args[0] instanceof Integer ? (Integer)args[0]-1 : -1;
        switch (method.getName()) {
            case "getColumnOrdinals": return Collections.unmodifiableSet(ordinals);
            case "getColumnName": return plan.columns.get(i).target;
            case "getColumnType": return types[i];
            case "getPrecision": return precision[i];
            case "getScale": return scale[i];
            case "next": return next();
            case "getRowData": return row();
            case "equals": return proxy==args[0];
            case "hashCode": return System.identityHashCode(proxy);
            case "toString": return "Ferron bulk rows";
            default: throw new SQLFeatureNotSupportedException(method.getName());
        }
    }
}
