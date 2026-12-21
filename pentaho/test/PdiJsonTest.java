package ferron;

import com.google.gson.*;
import java.io.*;
import java.time.DateTimeException;
import java.util.Date;
import static java.nio.charset.StandardCharsets.UTF_8;

public class PdiJsonTest {
    private static Ferron.Responses messages(String json) {
        return PdiJson.open(new ByteArrayInputStream(json.getBytes(UTF_8)));
    }

    private static void expectFailure(String json) throws Exception {
        try {
            messages(json).next();
            throw new AssertionError("Malformed worker message accepted");
        } catch (IOException | IllegalStateException | JsonParseException expected) {
            // Never emit a partially decoded batch.
        }
    }

    public static void main(String[] args) throws Exception {
        String payload = "[null,42,true,{\"nested\":[1,\"A\\nB\"]},[0.25,-3.0]]";
        String batch = "{\"work\":{\"chunkId\":\"chunk-1\",\"sequence\":1,\"action\":\"API\","
                + "\"rows\":[[1,4294967296,{\"lineStart\":\"2\"},{\"key\":[1,2]},\"rule-a\","
                + payload + ",[0]]]}}";
        String header = "{\"positionalV1\":[[\"id\",\"integer\"]]}";
        String report = "{\"report\":{\"status\":\"COMPLETED\",\"items\":[]}}";
        Ferron.Responses input = messages(header + "\n" + batch + "\n" + report + "\n");
        if (!input.next().equals(JsonParser.parseString(header))) throw new AssertionError("Schema");
        JsonObject work = input.next().getAsJsonObject("work");
        JsonArray row = work.getAsJsonArray("rows").get(0).getAsJsonArray();
        if (row.size() != 7 || row.get(1).getAsLong() != 4294967296L
                || !"rule-a".equals(row.get(4).getAsString())
                || !row.get(5).equals(JsonParser.parseString(payload)))
            throw new AssertionError(row);
        if (!input.next().equals(JsonParser.parseString(report))) throw new AssertionError("Report");
        expectFailure(batch.substring(0, batch.length() - 4));
        expectFailure(batch.replace(",[0]", ""));
        expectFailure(batch.replace(",[0]", ",[0],1"));
        expectFailure("{\"error\":\"worker failed\"}");

        DateColumn dates = DateColumn.from(JsonParser.parseString(
                "{\"dataType\":\"date\",\"format\":\"yyyy-MM-dd\",\"nullable\":false}").getAsJsonObject());
        com.google.gson.JsonObject spec = new com.google.gson.JsonObject();
        spec.addProperty("nullable", true);
        spec.addProperty("dataType", "integer");
        for (String mask : NumberColumn.INTEGERS) {
            spec.addProperty("format", mask);
            ColumnParser parser = ColumnParser.from(spec);
            String integerText = mask.contains(",") ? "1,234" : mask.endsWith("%") ? "123400%" : "0000000001234";
            if (!Long.valueOf(1234).equals(parser.parseText(integerText)) || parser.parseText(null) != null)
                throw new AssertionError(mask);
            for (String invalid : new String[]{"1.2", "1.0", "25%", "1,23", "9223372036854775808"}) {
                try {
                    parser.parseText(invalid);
                    throw new AssertionError(mask + " accepted " + invalid);
                } catch (NumberFormatException expectedFailure) { }
            }
        }
        spec.addProperty("dataType", "string");
        for (String[] example : new String[][]{{"UPPER","ni\u00f1o","NI\u00d1O"}, {"LOWER","ABC","abc"},
                {"0000000000000","42","0000000000042"}, {"0000000000000","12345678901234","12345678901234"},
                {"#############","0012","0012"}}) {
            spec.addProperty("format", example[0]);
            ColumnParser parser = ColumnParser.from(spec);
            if (!example[2].equals(parser.parseText(example[1])) || parser.parseText(null) != null
                    || !"".equals(parser.parseText(""))) throw new AssertionError(example[0]);
        }
        System.out.println("7 integer and 4 string masks passed");
        String[][] numeric = {
            {"#,##0.###", "1,234.567", "1234.567"}, {"0.00", "12.30", "12.30"},
            {"0000000000000", "0000000000042", "42"}, {"#.#", "1.2", "1.2"}, {"#", "42", "42"},
            {"###,###,###.#", "123,456.7", "123456.7"}, {"#######.###", "123.456", "123.456"},
            {"#####.###%", "12.5%", "0.125"}, {"$#,##0.00;($#,##0.00)", "($1,234.50)", "-1234.50"}
        };
        for (String type : new String[]{"Number", "BigNumber", "float"}) {
            for (String[] example : numeric) {
                com.google.gson.JsonObject field = new com.google.gson.JsonObject();
                field.addProperty("dataType", type);
                field.addProperty("format", example[0]);
                field.addProperty("nullable", false);
                ColumnParser parser = ColumnParser.from(field);
                Object value = parser.parseText(example[1]);
                Object expectedNumber = type.equals("BigNumber") ? new java.math.BigDecimal(example[2])
                        : (Object) Double.valueOf(example[2]);
                if (!expectedNumber.equals(value)) throw new AssertionError(type + example[0]);
                try {
                    parser.parseText(example[1] + "x");
                    throw new AssertionError("Trailing garbage");
                } catch (NumberFormatException expectedFailure) { }
            }
        }
        System.out.println("9 numeric masks passed");
        String[][] examples = {
            {"yyyy/MM/dd HH:mm:ss.SSS", "2022/03/22 14:05:09.123"},
            {"yyyy/MM/dd HH:mm:ss.SSS XXX", "2022/03/22 14:05:09.123 -06:00"},
            {"yyyy/MM/dd HH:mm:ss", "2022/03/22 14:05:09"},
            {"yyyy/MM/dd HH:mm:ss XXX", "2022/03/22 14:05:09 -06:00"},
            {"yyyyMMddHHmmss", "20220322140509"},
            {"yyyy/MM/dd", "2022/03/22"},
            {"yyyy-MM-dd", "2022-03-22"},
            {"yyyy-MM-dd HH:mm:ss", "2022-03-22 14:05:09"},
            {"yyyy-MM-dd HH:mm:ss XXX", "2022-03-22 14:05:09 -06:00"},
            {"yyyyMMdd", "20220322"},
            {"MM/dd/yyyy", "03/22/2022"},
            {"MM/dd/yyyy HH:mm:ss", "03/22/2022 14:05:09"},
            {"MM-dd-yyyy", "03-22-2022"},
            {"MM-dd-yyyy HH:mm:ss", "03-22-2022 14:05:09"},
            {"MM/dd/yy", "03/22/22"},
            {"MM-dd-yy", "03-22-22"},
            {"dd/MM/yyyy", "22/03/2022"},
            {"dd-MM-yyyy", "22-03-2022"},
            {"yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "2022-03-22T14:05:09.123-06:00"},
            {"yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "2022-03-22T14:05:09.123Z"},
            {"yyyy-MM-dd'T'HH:mm:ss", "2022-03-22T14:05:09"},
        };
        for (String[] example : examples) {
            String mask = example[0];
            com.google.gson.JsonObject field = new com.google.gson.JsonObject();
            field.addProperty("format", mask);
            field.addProperty("dataType", "date");
            field.addProperty("nullable", false);
            DateColumn column = DateColumn.from(field);
            java.time.LocalDateTime local = java.time.LocalDate.of(2022, 3, 22).atStartOfDay();
            if (mask.contains("HH")) local = local.withHour(14).withMinute(5).withSecond(9);
            if (mask.contains("SSS")) local = local.withNano(123000000);
            java.time.ZoneId zone = mask.endsWith("XXX") ? java.time.ZoneOffset.ofHours(-6)
                    : mask.endsWith("'Z'") ? java.time.ZoneOffset.UTC : java.time.ZoneId.systemDefault();
            if (column.parseText(example[1]).getTime() != local.atZone(zone).toInstant().toEpochMilli())
                throw new AssertionError(mask);
            try {
                column.parseText(example[1] + "x");
                throw new AssertionError("Unexpected suffix " + mask);
            } catch (DateTimeException expectedFailure) { }
        }
        System.out.println("21 date masks passed");
        JsonPrimitive leap = new JsonPrimitive("2024-02-29");
        Date first = dates.parse(leap);
        long expected = first.getTime();
        first.setTime(0);
        if (dates.parse(leap).getTime() != expected) throw new AssertionError("Shared date");
        for (int i = 0; i < 2; i++) {
            try {
                dates.parse(new JsonPrimitive("2023-02-29"));
                throw new AssertionError("Invalid date cached");
            } catch (DateTimeException invalid) {
                // Both attempts must reject the impossible date.
            }
        }
        // Fill the cache beyond capacity, revisit evicted dates and verify every value.
        java.time.LocalDate base = java.time.LocalDate.of(2000, 1, 1);
        for (int i = 0; i < 10000; i++) {
            java.time.LocalDate day = base.plusDays(i < 5000 ? i : 9999 - i);
            long millis = day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            if (dates.parseText(day.toString()).getTime() != millis) throw new AssertionError(day);
        }
        System.out.println("PDI positional JSON and date cache passed");
    }
}
