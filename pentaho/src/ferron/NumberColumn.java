package ferron;

import com.google.gson.*;
import java.math.BigDecimal;
import java.text.*;
import java.util.*;
import java.util.regex.Pattern;

final class NumberColumn extends ColumnParser {
    static final List<String> FORMATS = Arrays.asList(
            "#,##0.###", "0.00", "0000000000000", "#.#", "#", "###,###,###.#",
            "#######.###", "#####.###%", "$#,##0.00;($#,##0.00)");
    static final List<String> INTEGERS = Arrays.asList(
            "#,##0", "0", "0000000000000", "#", "###,###,###", "#######", "#####%");
    private static final Pattern GROUPED = Pattern.compile(
            "[-($]*[0-9]{1,3}(?:,[0-9]{3})+(?:[.][0-9]+)?[)]?");
    private final boolean big, integer, nullable;
    private final DecimalFormat decimal;

    static boolean supports(String type) {
        return "float".equals(type) || "Number".equals(type) || "BigNumber".equals(type);
    }

    private static String mask(JsonObject field) {
        JsonElement value = field.get("format");
        if (value == null) return null;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString() ||
                !("integer".equals(field.get("dataType").getAsString()) ? INTEGERS : FORMATS).contains(value.getAsString()))
            throw new IllegalArgumentException("Invalid numeric format for " + field.get("propertyName"));
        return value.getAsString();
    }

    NumberColumn(JsonObject field) {
        super(mask(field));
        integer = "integer".equals(field.get("dataType").getAsString());
        big = "BigNumber".equals(field.get("dataType").getAsString());
        nullable = field.get("nullable").getAsBoolean();
        decimal = pattern == null ? null : new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US));
        if (decimal != null) {
            decimal.setParseBigDecimal(true);
            decimal.setParseIntegerOnly(integer);
        }
    }

    @Override Number parseText(String text) {
        if (text == null || text.isEmpty()) {
            if (nullable) return null;
            throw new NumberFormatException();
        }
        if (decimal == null) return new BigDecimal(text);
        // DecimalFormat accepts partial input and misplaced grouping separators.
        if (text.indexOf(',') >= 0 && (!decimal.isGroupingUsed() || !GROUPED.matcher(text).matches()))
            throw new NumberFormatException();
        ParsePosition pos = new ParsePosition(0);
        Number parsed = decimal.parse(text, pos);
        if (!(parsed instanceof BigDecimal) || pos.getIndex() != text.length())
            throw new NumberFormatException();
        if (integer) {
            try {
                return ((BigDecimal) parsed).longValueExact();
            } catch (ArithmeticException outOfRangeOrFractional) {
                throw new NumberFormatException("Expected an exact signed 64-bit integer");
            }
        }
        if (big) return parsed;
        double value = parsed.doubleValue();
        if (!Double.isFinite(value)) throw new NumberFormatException();
        return value;
    }
}
