package ferron.pentaho.output;

import java.sql.*;
import java.util.*;

final class Destination {
    private Destination() {}

    private static String quote(String id, String q) throws SQLException {
        if (id == null || id.trim().isEmpty()) throw new SQLException("Missing identifier");
        if (q == null || q.trim().isEmpty()) {
            if (!id.matches("[A-Za-z_][A-Za-z0-9_]*")) throw new SQLException("Invalid identifier");
            return id;
        }
        String end = q.equals("[") ? "]" : q;
        if (id.contains(q) || id.contains(end)) throw new SQLException("Invalid identifier");
        return q + id + end;
    }

    static String qualifiedName(Connection c, String schema, String table) throws SQLException {
        String q = c.getMetaData().getIdentifierQuoteString();
        String name = quote(table, q);
        if (schema != null && !schema.isEmpty()) name = quote(schema, q) + "." + name;
        return name;
    }

    static Map<String,Integer> columns(Connection c, String schema, String table) throws SQLException {
        String name = qualifiedName(c, schema, table);
        Map<String,Integer> result = new LinkedHashMap<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + name + " WHERE 1=0")) {
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++)
                result.put(md.getColumnName(i), md.getColumnType(i));
        }
        return result;
    }

    static int[] types(Connection connection, String schema, String table, String[] targets) throws SQLException {
        Map<String,Integer> columns = columns(connection, schema, table);
        int[] result = new int[targets.length];
        for (int i = 0; i < targets.length; i++) {
            Integer type = columns.get(targets[i]);
            if (type == null) throw new SQLException("Unknown target column");
            result[i] = type;
        }
        return result;
    }
}
