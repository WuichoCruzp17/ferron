package ferron.pentaho.output;

import java.sql.*;
import java.util.*;
import static ferron.pentaho.output.TextLimit.Unit.*;

/** Resolve vendor semantics only when length validation is requested. */
final class TextLimits {
    private TextLimits() {}

    static TextLimit[] resolve(Connection db, String schema, String table, DestinationColumn[] columns)
            throws SQLException {
        String product = db.getMetaData().getDatabaseProductName();
        if (product == null) product = "";
        Map<String,TextLimit> special = Collections.emptyMap();
        if ("Microsoft SQL Server".equals(product)) special = sqlServer(db, schema, table);
        if ("Oracle".equals(product)) special = oracle(db, schema, table);
        TextLimit[] result = new TextLimit[columns.length];
        for (int i = 0; i < columns.length; i++) {
            DestinationColumn column = columns[i];
            if (!column.textLength().isPresent()) continue;
            switch (product) {
                case "PostgreSQL": case "MySQL": case "MariaDB":
                    result[i] = new TextLimit(column.precision, CODE_POINTS);
                    break;
                case "H2": case "HSQL Database Engine": case "Apache Derby":
                    result[i] = new TextLimit(column.precision, UTF16_UNITS);
                    break;
                default:
                    result[i] = special.get(column.name);
            }
        }
        return result;
    }

    private static Map<String,TextLimit> sqlServer(Connection db, String schema, String table) throws SQLException {
        boolean temp = table.startsWith("#");
        String catalog = temp ? "tempdb." : "";
        String sql = "SELECT name,system_type_id,max_length,COLLATIONPROPERTY(collation_name,'CodePage') "
                + "FROM " + catalog + "sys.columns WHERE object_id=OBJECT_ID(?)";
        try (PreparedStatement stmt = db.prepareStatement(sql)) {
            stmt.setNString(1, temp ? "tempdb.." + Destination.qualifiedName(db, null, table)
                    : Destination.qualifiedName(db, schema, table));
            Map<String,TextLimit> result = new HashMap<>();
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    int type = rs.getInt(2), bytes = rs.getInt(3);
                    if (bytes <= 0) continue; // MAX
                    if (type == 231 || type == 239) // nvarchar, nchar
                        result.put(rs.getString(1), new TextLimit(bytes / 2, UTF16_UNITS));
                    else if (type == 167 || type == 175) { // varchar, char
                        int codePage = rs.getInt(4);
                        if (codePage == 65001 || codePage == 1252)
                            result.put(rs.getString(1), new TextLimit(bytes, codePage == 65001 ? UTF8_BYTES : CP1252_BYTES));
                    }
                }
            }
            return result;
        }
    }

    private static Map<String,TextLimit> oracle(Connection db, String schema, String table) throws SQLException {
        String sql = "SELECT column_name,char_used,char_length,data_length,"
                + "(SELECT value FROM nls_database_parameters WHERE parameter='NLS_CHARACTERSET') "
                + "FROM all_tab_columns WHERE owner=COALESCE(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA')) "
                + "AND table_name=? AND data_type IN ('VARCHAR2','CHAR')";
        try (PreparedStatement stmt = db.prepareStatement(sql)) {
            stmt.setString(1, schema);
            stmt.setString(2, table);
            Map<String,TextLimit> result = new HashMap<>();
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    TextLimit limit = oracleLimit(rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getString(5));
                    if (limit != null) result.put(rs.getString(1), limit);
                }
            }
            return result;
        }
    }

    static TextLimit oracleLimit(String semantics, int chars, int bytes, String charset) {
        if (!"AL32UTF8".equals(charset)) return null;
        if ("C".equals(semantics) && chars > 0) return new TextLimit(chars, CODE_POINTS);
        if ("B".equals(semantics) && bytes > 0) return new TextLimit(bytes, UTF8_BYTES);
        return null;
    }
}
