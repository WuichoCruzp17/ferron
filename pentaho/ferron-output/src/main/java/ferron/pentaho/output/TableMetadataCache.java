package ferron.pentaho.output;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.*;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.core.xml.XMLHandler;
import org.w3c.dom.Node;

/** A versioned, immutable snapshot. No JDBC handles or source values survive the lookup. */
final class TableMetadataCache {
    static final String TAG = "ferron_metadata_cache";
    static final TableMetadataCache OFF = new TableMetadataCache(false, false, "", new Column[0]);
    static final TableMetadataCache NEW = new TableMetadataCache(true, false, "", new Column[0]);
    final boolean enabled, validate;
    private final String signature;
    private final Column[] columns;

    private TableMetadataCache(boolean enabled, boolean validate, String signature, Column[] columns) {
        this.enabled = enabled;
        this.validate = validate;
        this.signature = signature;
        this.columns = columns;
    }

    private static final class Column {
        final String name, typeName;
        final int type, precision, scale, nullable;
        Column(ResultSetMetaData md, int i) throws SQLException {
            name = md.getColumnName(i);
            typeName = Objects.toString(md.getColumnTypeName(i), "");
            type = md.getColumnType(i);
            precision = md.getPrecision(i);
            scale = md.getScale(i);
            nullable = md.isNullable(i);
        }

        Column(Node node) {
            name = Objects.requireNonNull(XMLHandler.getTagValue(node, "target_name"));
            typeName = Objects.toString(XMLHandler.getTagValue(node, "type_name"), "");
            type = Integer.parseInt(XMLHandler.getTagValue(node, "jdbc_type"));
            precision = Integer.parseInt(XMLHandler.getTagValue(node, "precision"));
            scale = Integer.parseInt(XMLHandler.getTagValue(node, "scale"));
            nullable = Integer.parseInt(XMLHandler.getTagValue(node, "nullable"));
        }

        String xml() {
            return "<column>" + XMLHandler.addTagValue("target_name", name)
                    + XMLHandler.addTagValue("type_name", typeName)
                    + XMLHandler.addTagValue("jdbc_type", type)
                    + XMLHandler.addTagValue("precision", precision)
                    + XMLHandler.addTagValue("scale", scale)
                    + XMLHandler.addTagValue("nullable", nullable) + "</column>";
        }
    }

    boolean reusable() { return enabled && !signature.isEmpty(); }

    String xml() {
        StringBuilder out = new StringBuilder("<" + TAG + ">");
        out.append(XMLHandler.addTagValue("version", "1"))
           .append(XMLHandler.addTagValue("enabled", enabled))
           .append(XMLHandler.addTagValue("validate", validate))
           .append(XMLHandler.addTagValue("signature", signature));
        for (Column column : columns) out.append(column.xml());
        return out.append("</").append(TAG).append(">\n").toString();
    }

    static TableMetadataCache read(Node node) {
        if (node == null || !"1".equals(XMLHandler.getTagValue(node, "version"))
                || !"Y".equals(XMLHandler.getTagValue(node, "enabled"))) return OFF;
        boolean validate = "Y".equals(XMLHandler.getTagValue(node, "validate"));
        try {
            Column[] columns = new Column[XMLHandler.countNodes(node, "column")];
            for (int i = 0; i < columns.length; i++)
                columns[i] = new Column(XMLHandler.getSubNodeByNr(node, "column", i));
            return new TableMetadataCache(true, validate,
                    Objects.toString(XMLHandler.getTagValue(node, "signature"), ""), columns);
        } catch (NumberFormatException | NullPointerException invalid) {
            return new TableMetadataCache(true, validate, "", new Column[0]);
        }
    }

    static TableMetadataCache repository(String xml) {
        if (xml == null || xml.contains("<!")) return OFF;
        try { return read(XMLHandler.loadXMLString(xml, TAG)); }
        catch (Exception invalid) { return OFF; }
    }

    static final class Lookup {
        private final String reference, schema, table;
        private final String[] sources, targets;
        private final ValueMetaInterface[] fields;

        Lookup(String reference, String schema, String table, String[] sources, String[] targets,
               ValueMetaInterface[] fields) {
            this.reference = reference;
            this.schema = schema == null ? "" : schema;
            this.table = table;
            this.sources = sources;
            this.targets = targets;
            this.fields = fields;
        }

        private String signature(Connection c, Column[] columns) {
            try { return identify(c, columns); }
            catch (SQLException | AbstractMethodError | UnsupportedOperationException unavailable) {
                // A driver may expose column types without a stable connection identity.
                return "";
            }
        }

        private String identify(Connection c, Column[] columns) throws SQLException {
            DatabaseMetaData md = c.getMetaData();
            String url = md.getURL();
            if (url == null || url.isEmpty()) return "";
            String current = "";
            if (schema.isEmpty() && md.supportsSchemasInDataManipulation()) {
                current = c.getSchema();
                if (current == null) return "";
            }
            // Hash the resolved identity instead of persisting connection details in the KTR.
            try {
                MessageDigest hash = MessageDigest.getInstance("SHA-256");
                for (String part : new String[]{reference, url, md.getUserName(), c.getCatalog(),
                        current, schema, table, md.getDriverName()}) update(hash, part);
                for (int i = 0; i < targets.length; i++) {
                    update(hash, sources[i]);
                    update(hash, targets[i]);
                    update(hash, Integer.toString(fields[i].getType()));
                    Column column = columns[i];
                    update(hash, column.name);
                    update(hash, column.typeName);
                    update(hash, column.type + "," + column.precision + "," + column.scale + "," + column.nullable);
                }
                return Base64.getEncoder().encodeToString(hash.digest());
            } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        }

        private static void update(MessageDigest hash, String part) {
            if (part == null) part = "";
            hash.update((part.length() + ":" + part).getBytes(StandardCharsets.UTF_8));
        }

        TableMetadataCache capture(Connection c, boolean validate) throws SQLException {
            String name = Destination.qualifiedName(c, schema, table);
            Map<String,Column> available = new HashMap<>();
            try (Statement s = c.createStatement();
                 ResultSet rs = s.executeQuery("SELECT * FROM " + name + " WHERE 1=0")) {
                ResultSetMetaData md = rs.getMetaData();
                for (int i = 1; i <= md.getColumnCount(); i++)
                    available.put(md.getColumnName(i), new Column(md, i));
            }
            Column[] columns = new Column[targets.length];
            for (int i = 0; i < targets.length; i++) {
                columns[i] = available.get(targets[i]);
                if (columns[i] == null) throw new SQLException("Unmapped destination column");
            }
            return new TableMetadataCache(true, validate, signature(c, columns), columns);
        }

        int[] resolve(Connection c, TableMetadataCache cache, boolean truncate) throws SQLException {
            if (!cache.enabled || cache.columns.length != targets.length || cache.signature.isEmpty()
                    || !cache.signature.equals(signature(c, cache.columns)))
                return Destination.types(c, schema, table, targets);
            if (cache.validate || truncate) {
                TableMetadataCache live = capture(c, true);
                if (!live.signature.equals(cache.signature)) throw new Changed();
            }
            int[] types = new int[targets.length];
            for (int i = 0; i < types.length; i++) types[i] = cache.columns[i].type;
            return types;
        }
    }

    static final class Changed extends SQLException {
        private static final long serialVersionUID = 1L;
    }
}
