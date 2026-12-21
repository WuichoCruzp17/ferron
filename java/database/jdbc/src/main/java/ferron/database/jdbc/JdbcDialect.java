package ferron.database.jdbc;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;

/** One optional qualifier, as stored by Table Output. Dual-mode drivers use the current catalog. */
public final class JdbcDialect {
    public enum Namespace { SCHEMA, CATALOG, NONE }

    public final Namespace namespace;
    private final String quote;
    private final String separator;
    private final boolean prefix;

    public static JdbcDialect detect(DatabaseMetaData meta) throws SQLException {
        String quote = meta.getIdentifierQuoteString();
        if (meta.supportsSchemasInDataManipulation()) return schema(quote);
        if (meta.supportsCatalogsInDataManipulation())
            return new JdbcDialect(Namespace.CATALOG, quote, meta.getCatalogSeparator(), meta.isCatalogAtStart());
        return new JdbcDialect(Namespace.NONE, quote, null, true);
    }

    static JdbcDialect schema(String quote) {
        return new JdbcDialect(Namespace.SCHEMA, quote, ".", true);
    }

    private JdbcDialect(Namespace namespace, String quote, String separator, boolean prefix) {
        this.namespace = namespace;
        this.quote = quote;
        this.separator = separator;
        this.prefix = prefix;
    }

    public String table(String qualifier, String table) {
        String name = identifier(table);
        if (qualifier == null || qualifier.isEmpty()) return name;
        if (namespace == Namespace.NONE || separator == null || separator.trim().isEmpty())
            throw new IllegalArgumentException("Driver cannot qualify the table");
        String part = identifier(qualifier);
        return prefix ? part + separator + name : name + separator + part;
    }

    String identifier(String name) {
        if (name == null || name.trim().isEmpty() || name.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Invalid identifier");
        if (quote == null || quote.trim().isEmpty()) {
            if (!name.matches("[a-zA-Z_][a-zA-Z_0-9]*"))
                throw new IllegalArgumentException("Driver cannot quote this identifier");
            return name;
        }
        String end = "[".equals(quote) ? "]" : quote;
        if (name.contains(end) || name.contains(quote))
            throw new IllegalArgumentException("Embedded identifier delimiter");
        return quote + name + end;
    }
}
