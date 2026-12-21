package ferron.database.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable insert plan. Identifiers are logical names. Each adapter must
 * validate and quote them using its own dialect before constructing SQL. */
public final class WritePlan {
    public enum Transaction { WRITER_MANAGED, CALLER_MANAGED }

    public static final class Column {
        public final int sourceIndex;
        public final String target;

        public Column(int sourceIndex, String target) {
            if (sourceIndex < 0) throw new IllegalArgumentException("Negative source index");
            this.sourceIndex = sourceIndex;
            this.target = identifier(target);
        }
    }

    public final String schema;
    public final String table;
    public final List<Column> columns;
    public final Transaction transaction;

    /** A null schema selects the connection's default schema. */
    public WritePlan(String schema, String table, List<Column> columns, Transaction transaction) {
        this.schema = schema == null ? null : identifier(schema);
        this.table = identifier(table);
        this.transaction = Objects.requireNonNull(transaction, "transaction");
        List<Column> copy = new ArrayList<>(columns);
        if (copy.isEmpty()) throw new IllegalArgumentException("No columns mapped");
        Set<String> targets = new HashSet<>();
        for (Column column : copy) {
            if (!targets.add(column.target)) throw new IllegalArgumentException("Duplicate target");
        }
        this.columns = Collections.unmodifiableList(copy);
    }

    private static String identifier(String value) {
        if (value == null || value.trim().isEmpty() || value.indexOf('\0') >= 0)
            throw new IllegalArgumentException("Invalid identifier");
        return value;
    }

    Object[] project(Object[] row) {
        if (row == null) throw new IllegalArgumentException("Missing row");
        Object[] values = new Object[columns.size()];
        for (int i = 0; i < values.length; i++) {
            int index = columns.get(i).sourceIndex;
            if (index >= row.length) throw new IllegalArgumentException("Missing source column " + index);
            values[i] = row[index];
        }
        return values;
    }
}
