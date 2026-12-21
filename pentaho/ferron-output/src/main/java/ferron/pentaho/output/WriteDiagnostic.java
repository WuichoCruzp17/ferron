package ferron.pentaho.output;

import ferron.database.core.WritePlan;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.*;

/** Only allow structured identifiers and known reason codes into Spoon logs. */
final class WriteDiagnostic {
    private static final Pattern CONTEXT = Pattern.compile(
        "(?iu)^COPY [^\\r\\n,]+,\\s*(?:line|l[ií]nea)\\s+(\\d{1,19})\\b" +
        "(?:,\\s*(?:column|columna)\\s+([\\p{L}_][\\p{L}\\p{N}_$ ]{0,62}):)?");

    private WriteDiagnostic() {}

    private static String reason(String state) {
        switch (state) {
            case "23505": return "duplicate key";
            case "23502": return "null in required column";
            case "23503": return "foreign key violation";
            case "23514": return "check constraint violation";
            case "22001": return "value too long for column";
            case "22003": return "numeric value out of range";
            case "22007": case "22008": return "invalid date or time";
            case "22P02": return "invalid input for column type";
            case "22P04": return "invalid COPY format";
            case "22021": return "invalid character encoding";
            case "42501": return "insufficient privileges";
            case "42P01": return "table not found";
            case "42703": return "column not found";
            case "57014": return "operation cancelled";
            case "40P01": return "deadlock";
            case "40001": return "serialization failure";
            default: return state.startsWith("08") ? "connection failure" : "database error";
        }
    }

    private static Object field(Object source, String getter) {
        if (source == null) return null;
        try { return source.getClass().getMethod(getter).invoke(source); }
        catch (ReflectiveOperationException | RuntimeException ignored) { return null; }
    }

    private static void name(StringBuilder message, String label, Object value) {
        if (value instanceof String && ((String)value).matches("[\\p{L}\\p{N}_$ .-]{1,128}"))
            message.append(' ').append(label).append('=').append(value);
    }

    static String describe(Throwable error, String database, WritePlan plan) {
        StringBuilder result = new StringBuilder();
        name(result, "database", database);
        name(result, "schema", plan.schema);
        name(result, "table", plan.table);
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        Deque<Throwable> queue = new ArrayDeque<>();
        queue.add(error);
        String state = null;
        Object server = null;
        while (!queue.isEmpty() && seen.size() < 32) {
            Throwable cause = queue.removeFirst();
            if (!seen.add(cause)) continue;
            if (cause instanceof SQLException) {
                SQLException sql = (SQLException)cause;
                String code = sql.getSQLState();
                Object info = field(sql, "getServerErrorMessage");
                if (code != null && code.matches("[A-Z0-9]{5}") && (state == null || info != null)) {
                    state = code;
                    server = info;
                    if (server != null) break;
                }
                if (sql.getNextException() != null) queue.add(sql.getNextException());
            }
            if (cause.getCause() != null) queue.add(cause.getCause());
        }
        if (state == null) return result.append(" SQLState=unavailable").toString();
        result.append(" SQLState=").append(state).append(" reason=").append(reason(state));
        name(result, "constraint", field(server, "getConstraint"));
        Object column = field(server, "getColumn");
        Object where = field(server, "getWhere");
        if (where instanceof String) {
            Matcher m = CONTEXT.matcher((String)where);
            if (m.find()) {
                result.append(" copyLine=").append(m.group(1));
                if (column == null) column = m.group(2);
            }
        }
        name(result, "column", column);
        return result.toString();
    }
}
