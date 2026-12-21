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
    static final TableMetadataCache OFF = new TableMetadataCache(false, false, "", new DestinationColumn[0]);
    static final TableMetadataCache NEW = new TableMetadataCache(true, false, "", new DestinationColumn[0]);
    final boolean enabled, validate;
    private final String signature;
    private final DestinationColumn[] columns;

    private TableMetadataCache(boolean enabled, boolean validate, String signature, DestinationColumn[] columns) {
        this.enabled = enabled;
        this.validate = validate;
        this.signature = signature;
        this.columns = columns;
    }

    private static DestinationColumn readColumn(Node node) {
        return new DestinationColumn(XMLHandler.getTagValue(node, "target_name"),
                XMLHandler.getTagValue(node, "type_name"),
                Integer.parseInt(XMLHandler.getTagValue(node, "jdbc_type")),
                Integer.parseInt(XMLHandler.getTagValue(node, "precision")),
                Integer.parseInt(XMLHandler.getTagValue(node, "scale")),
                Integer.parseInt(XMLHandler.getTagValue(node, "nullable")));
    }

    private static String columnXml(DestinationColumn column) {
        return "<column>" + XMLHandler.addTagValue("target_name", column.name)
                + XMLHandler.addTagValue("type_name", column.typeName)
                + XMLHandler.addTagValue("jdbc_type", column.type)
                + XMLHandler.addTagValue("precision", column.precision)
                + XMLHandler.addTagValue("scale", column.scale)
                + XMLHandler.addTagValue("nullable", column.nullable) + "</column>";
    }

    Map<String,DestinationColumn> preview() {
        Map<String,DestinationColumn> result = new HashMap<>();
        for (DestinationColumn column : columns) result.put(column.name, column);
        return result;
    }

    boolean reusable() { return enabled && !signature.isEmpty(); }

    String xml() {
        StringBuilder out = new StringBuilder("<" + TAG + ">");
        out.append(XMLHandler.addTagValue("version", "1"))
           .append(XMLHandler.addTagValue("enabled", enabled))
           .append(XMLHandler.addTagValue("validate", validate))
           .append(XMLHandler.addTagValue("signature", signature));
        for (DestinationColumn column : columns) out.append(columnXml(column));
        return out.append("</").append(TAG).append(">\n").toString();
    }

    static TableMetadataCache read(Node node) {
        if (node == null || !"1".equals(XMLHandler.getTagValue(node, "version"))
                || !"Y".equals(XMLHandler.getTagValue(node, "enabled"))) return OFF;
        boolean validate = "Y".equals(XMLHandler.getTagValue(node, "validate"));
        try {
            DestinationColumn[] columns = new DestinationColumn[XMLHandler.countNodes(node, "column")];
            for (int i = 0; i < columns.length; i++)
                columns[i] = readColumn(XMLHandler.getSubNodeByNr(node, "column", i));
            return new TableMetadataCache(true, validate,
                    Objects.toString(XMLHandler.getTagValue(node, "signature"), ""), columns);
        } catch (NumberFormatException | NullPointerException invalid) {
            return new TableMetadataCache(true, validate, "", new DestinationColumn[0]);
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

        private String signature(Connection c, DestinationColumn[] columns) {
            try { return identify(c, columns); }
            catch (SQLException | AbstractMethodError | UnsupportedOperationException unavailable) {
                // A driver may expose column types without a stable connection identity.
                return "";
            }
        }

        private String identify(Connection c, DestinationColumn[] columns) throws SQLException {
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
                    DestinationColumn column = columns[i];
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
            Map<String,DestinationColumn> available = Destination.columns(c, schema, table);
            DestinationColumn[] columns = new DestinationColumn[targets.length];
            for (int i = 0; i < targets.length; i++) {
                columns[i] = available.get(targets[i]);
                if (columns[i] == null) throw new SQLException("Unmapped destination column");
            }
            return new TableMetadataCache(true, validate, signature(c, columns), columns);
        }

        TextLimit[] textLimits(Connection c, DestinationColumn[] columns) throws SQLException {
            return TextLimits.resolve(c, schema, table, columns);
        }

        DestinationColumn[] resolveColumns(Connection c, TableMetadataCache cache, boolean truncate) throws SQLException {
            if (!matches(c, cache)) return capture(c, false).columns;
            return checked(c, cache, truncate).clone();
        }

        private boolean matches(Connection c, TableMetadataCache cache) {
            return cache.enabled && cache.columns.length == targets.length && !cache.signature.isEmpty()
                    && cache.signature.equals(signature(c, cache.columns));
        }

        int[] resolve(Connection c, TableMetadataCache cache, boolean truncate) throws SQLException {
            if (!matches(c, cache)) return Destination.types(c, schema, table, targets);
            DestinationColumn[] columns = checked(c, cache, truncate);
            int[] types = new int[targets.length];
            for (int i = 0; i < types.length; i++) types[i] = columns[i].type;
            return types;
        }

        private DestinationColumn[] checked(Connection c, TableMetadataCache cache, boolean truncate) throws SQLException {
            if (cache.validate || truncate) {
                TableMetadataCache live = capture(c, true);
                if (!live.signature.equals(cache.signature)) throw new Changed();
            }
            return cache.columns;
        }
    }

    static final class Changed extends SQLException {
        private static final long serialVersionUID = 1L;
    }
}
