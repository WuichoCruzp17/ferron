package ferron.pentaho.output;

import java.sql.*;
import ferron.database.jdbc.JdbcDialect;
import java.util.*;

final class Destination {
    private Destination() {}

    static String qualifiedName(Connection c, String schema, String table) throws SQLException {
        try {
            return JdbcDialect.detect(c.getMetaData()).table(schema, table);
        } catch (IllegalArgumentException e) {
            throw new SQLException("Unsupported table or qualifier", e);
        }
    }

    static Set<String> tables(Connection c, String qualifier) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        JdbcDialect dialect = JdbcDialect.detect(md);
        boolean schemas = dialect.namespace == JdbcDialect.Namespace.SCHEMA;
        boolean catalogs = dialect.namespace == JdbcDialect.Namespace.CATALOG;
        boolean specified = qualifier != null && !qualifier.isEmpty();
        if (specified && !schemas && !catalogs) throw new SQLException("No namespace support");
        String catalog = null;
        if (catalogs && specified) catalog = qualifier;
        else if (md.supportsCatalogsInDataManipulation()) catalog = c.getCatalog();
        String schema = schemas && specified ? qualifier : null;
        if (schemas && !specified) {
            try { schema = c.getSchema(); }
            catch (SQLFeatureNotSupportedException | AbstractMethodError ignored) {
                // Older drivers may expose only getTables.
            }
        }
        Set<String> names = new TreeSet<>();
        try (ResultSet rs = md.getTables(catalog, schema, "%", new String[]{"TABLE", "BASE TABLE"})) {
            while (rs.next()) {
                if (schema != null && !schema.equals(rs.getString("TABLE_SCHEM"))) continue;
                String current = rs.getString("TABLE_CAT");
                if (catalog != null && current != null && !catalog.equals(current)) continue;
                names.add(rs.getString("TABLE_NAME"));
            }
        }
        return names;
    }

    static Map<String,DestinationColumn> columns(Connection c, String schema, String table) throws SQLException {
        return readColumns(c, schema, table, DestinationColumn::read);
    }

    private interface Reader<T> {
        T read(ResultSetMetaData md, int index) throws SQLException;
    }

    private static <T> Map<String,T> readColumns(Connection c, String schema, String table, Reader<T> reader)
            throws SQLException {
        String name = qualifiedName(c, schema, table);
        Map<String,T> result = new LinkedHashMap<>();
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT * FROM " + name + " WHERE 1=0")) {
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++)
                result.put(md.getColumnName(i), reader.read(md, i));
        }
        return result;
    }

    static int[] types(Connection connection, String schema, String table, String[] targets) throws SQLException {
        Map<String,Integer> columns = readColumns(connection, schema, table, ResultSetMetaData::getColumnType);
        int[] result = new int[targets.length];
        for (int i = 0; i < targets.length; i++) {
            Integer type = columns.get(targets[i]);
            if (type == null) throw new SQLException("Unknown target column");
            result[i] = type;
        }
        return result;
    }
}
