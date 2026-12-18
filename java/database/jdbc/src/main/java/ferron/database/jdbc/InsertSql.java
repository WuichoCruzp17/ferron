package ferron.database.jdbc;

import ferron.database.core.WritePlan;
import java.util.StringJoiner;

final class InsertSql {
    private InsertSql() {}

    static String build(WritePlan plan, String quote) {
        String table = identifier(plan.table, quote);
        if (plan.schema != null) table = identifier(plan.schema, quote) + "." + table;
        StringJoiner columns = new StringJoiner(", ");
        StringJoiner parameters = new StringJoiner(", ");
        for (WritePlan.Column column : plan.columns) {
            columns.add(identifier(column.target, quote));
            parameters.add("?");
        }
        return "INSERT INTO " + table + " (" + columns + ") VALUES (" + parameters + ")";
    }

    private static String identifier(String name, String quote) {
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
