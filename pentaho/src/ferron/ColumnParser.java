package ferron;

import com.google.gson.JsonObject;

// Local PDI conversions consume the original CSV text in both transports.
abstract class ColumnParser {
    final String pattern;

    ColumnParser(String pattern) { this.pattern = pattern; }

    abstract Object parseText(String text);

    static ColumnParser from(JsonObject column) {
        String type = column.get("dataType").getAsString();
        if ("string".equals(type) && column.has("format")) return new StringColumn(column);
        if ("integer".equals(type) || NumberColumn.supports(type)) {
            if (!column.has("format") && !"BigNumber".equals(type)) return null;
            return new NumberColumn(column);
        }
        return DateColumn.from(column);
    }

    static String prepare(JsonObject column, ColumnParser parser) {
        column.remove("format");
        if (parser instanceof NumberColumn) column.addProperty("dataType", "string");
        else if ("Number".equals(column.get("dataType").getAsString())) column.addProperty("dataType", "float");
        return column.get("dataType").getAsString();
    }
}
