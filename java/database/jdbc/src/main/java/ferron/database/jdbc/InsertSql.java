package ferron.database.jdbc;

import ferron.database.core.WritePlan;
import java.util.StringJoiner;

final class InsertSql {
    private InsertSql() {}

    static String build(WritePlan plan, String quote) {
        return build(plan, JdbcDialect.schema(quote));
    }

    static String build(WritePlan plan, JdbcDialect dialect) {
        String table = dialect.table(plan.schema, plan.table);
        StringJoiner columns = new StringJoiner(", ");
        StringJoiner parameters = new StringJoiner(", ");
        for (WritePlan.Column column : plan.columns) {
            columns.add(dialect.identifier(column.target));
            parameters.add("?");
        }
        return "INSERT INTO " + table + " (" + columns + ") VALUES (" + parameters + ")";
    }
}
