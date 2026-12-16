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
