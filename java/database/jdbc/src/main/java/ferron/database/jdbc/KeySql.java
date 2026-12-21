package ferron.database.jdbc;

import ferron.database.core.WritePlan;
import java.util.*;

/** Prepared SQL and target-column indexes in placeholder order. */
public final class KeySql {
    public enum Operation { INSERT, UPDATE, DELETE, UPSERT }
    final String sql;
    final int[] order, keys;
    private final WritePlan plan;

    public static Set<String> validate(Operation op, String names, List<String> targets) {
        Set<String> keys = new LinkedHashSet<>();
        if (op == Operation.INSERT) return keys;
        for (String part : names.split(",", -1)) {
            String key = part.trim();
            if (key.isEmpty() || !targets.contains(key) || !keys.add(key))
                throw new IllegalArgumentException("Specify distinct mapped database key columns, separated by commas");
        }
        if (op != Operation.DELETE && keys.size() == targets.size())
            throw new IllegalArgumentException("Map a non-key column to write");
        return keys;
    }

    KeySql(WritePlan plan, JdbcDialect dialect, String product, Operation op, String names) {
        this.plan = plan;
        List<String> targets = new ArrayList<>();
        for (WritePlan.Column column : plan.columns) targets.add(column.target);
        Set<String> selected = validate(op, names, targets);
        List<Integer> params = new ArrayList<>(), keyIndexes = new ArrayList<>();
        StringJoiner where = new StringJoiner(" AND "), updates = new StringJoiner(", ");
        StringJoiner keyList = new StringJoiner(", "), columns = new StringJoiner(", "), marks = new StringJoiner(", ");
        for (int i = 0; i < targets.size(); i++) {
            String name = targets.get(i), id = dialect.identifier(name);
            columns.add(id);
            marks.add("?");
            if (selected.contains(name)) {
                keyIndexes.add(i);
                where.add(id + " = ?");
                keyList.add(id);
            } else {
                updates.add(id + (op == Operation.UPSERT ? " = EXCLUDED." + id : " = ?"));
                if (op == Operation.UPDATE) params.add(i);
            }
            if (op == Operation.UPSERT) params.add(i);
        }
        if (op != Operation.UPSERT) params.addAll(keyIndexes);
        order = params.stream().mapToInt(Integer::intValue).toArray();
        keys = keyIndexes.stream().mapToInt(Integer::intValue).toArray();
        String table = dialect.table(plan.schema, plan.table);
        switch (op) {
            case UPDATE: sql = "UPDATE " + table + " SET " + updates + " WHERE " + where; break;
            case DELETE: sql = "DELETE FROM " + table + " WHERE " + where; break;
            case UPSERT:
                if ("H2".equals(product))
                    sql = "MERGE INTO " + table + " (" + columns + ") KEY (" + keyList + ") VALUES (" + marks + ")";
                else if ("PostgreSQL".equals(product))
                    sql = InsertSql.build(plan, dialect) + " ON CONFLICT (" + keyList + ") DO UPDATE SET " + updates;
                else throw new IllegalArgumentException("UPSERT requires PostgreSQL or H2");
                break;
            default: throw new IllegalArgumentException("Expected a keyed operation");
        }
    }

    boolean supports(WritePlan candidate) { return plan == candidate; }
    boolean valid(Object[] row) {
        for (int index : keys) if (row[index] == null) return false;
        return true;
    }
}
