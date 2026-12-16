import com.google.gson.*;
import ferron.Ferron;
import java.io.IOException;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class ContractTest {
    private static final Path ROOT = Paths.get("tests/contract");

    private static JsonObject read(String name) throws IOException {
        return JsonParser.parseString(new String(Files.readAllBytes(ROOT.resolve(name)), UTF_8))
            .getAsJsonObject();
    }

    private static void check(boolean valid, Object detail) {
        if (!valid) throw new AssertionError(detail);
    }

    public static void main(String[] args) throws Exception {
        Path worker = Paths.get(args[0]);
        for (Ferron.Format format : Ferron.Format.values()) {
            verifyCases((csv, config, dispatcher) -> Ferron.executeBatch(worker, csv, config, format, dispatcher));
        }
        verifyEquivalence(worker, (csv, config, dispatcher) ->
            Ferron.executeBatch(worker, csv, config, Ferron.Format.POSITIONAL_V1, dispatcher));
        System.out.println("Shared Java contract passed in both formats");
    }

    interface Client {
        JsonObject execute(Path csv, JsonObject config, Ferron.Dispatcher dispatcher) throws Exception;
    }

    static void verifyCases(Client client) throws Exception {
        JsonObject config = read("config.json");
        JsonObject expected = read("expected.json");
        for (String mode : new String[]{"metrics", "full"}) {
            config.addProperty("reportMode", mode);
            for (JsonElement entry : expected.getAsJsonArray("cases")) {
                JsonObject scenario = entry.getAsJsonObject();
                String name = scenario.get("name").getAsString();
                boolean missing = "missing".equals(name);
                Path csv = ROOT.resolve(missing ? "missing.csv" : "input.csv");
                JsonArray payloads = new JsonArray();
                JsonObject report;
                try {
                    report = client.execute(csv, config, chunk -> {
                        check(expected.get("action").getAsString().equals(chunk.action()), chunk.action());
                        check(chunk.sequence() == 1, chunk.sequence());
                        for (JsonElement item : chunk.items()) {
                            payloads.add(item.getAsJsonObject().get("payload"));
                        }
                        if ("dispatcher".equals(name)) throw new IOException("database unavailable");
                        return chunk.items().size();
                    });
                } catch (IOException e) {
                    if (!missing || !e.getMessage().startsWith("Batch source error:")) throw e;
                    check(payloads.size() == 0, payloads);
                    continue;
                }
                check(!missing && payloads.equals(expected.get("payloads")), payloads);
                check(scenario.get("status").equals(report.get("status")), report);
                scenario.getAsJsonObject("metrics").entrySet().forEach(metric ->
                    check(metric.getValue().equals(report.getAsJsonObject("metrics").get(metric.getKey())), report));
                int count = 0;
                for (JsonElement item : report.getAsJsonArray("items")) {
                    if (scenario.get("itemStatus").equals(item.getAsJsonObject().get("status"))) count++;
                }
                check(count == scenario.get("itemCount").getAsInt(), report);
            }
        }
    }

    static void verifyEquivalence(Path worker, Client client) throws Exception {
        JsonObject config = read("config.json");
        config.addProperty("chunkSize", 1);
        config.addProperty("reportMode", "full");
        JsonArray columns = config.getAsJsonObject("schema").getAsJsonArray("columns");
        JsonObject extra = columns.get(2).getAsJsonObject().deepCopy();
        extra.addProperty("propertyName", "extra");
        extra.addProperty("dataType", "json");
        columns.add(extra);
        // Schema order differs from CSV order. The nullable note column is absent.
        columns.add(columns.remove(0));
        config.getAsJsonArray("rules").add(JsonParser.parseString(
            "{\"id\":\"match\",\"action\":\"UPDATE\",\"condition\":{\"operator\":\"equals\",\"field\":\"name\",\"value\":\"A\"}}"));
        Path csv = Files.createTempFile("ferron-equivalence", ".csv");
        try {
            Files.write(csv, "id,name,extra\n1,A,null\n2,B,\"[1,2]\"\n".getBytes(UTF_8));
            JsonArray original = new JsonArray();
            JsonArray decoded = new JsonArray();
            JsonObject a = Ferron.executeBatch(worker, csv, config, chunk -> {
                original.addAll(chunk.items());
                return chunk.items().size();
            });
            JsonObject b = client.execute(csv, config, chunk -> {
                decoded.addAll(chunk.items());
                return chunk.items().size();
            });
            a.remove("durationMs");
            b.remove("durationMs");
            check(a.equals(b), b);
            check(original.size() == 2 && original.equals(decoded), decoded);
            JsonObject first = decoded.get(0).getAsJsonObject();
            check("match".equals(first.get("ruleId").getAsString()), first);
            JsonObject payload = first.getAsJsonObject("payload");
            check(!payload.has("note") && payload.get("extra").isJsonNull(), payload);
        } finally {
            Files.deleteIfExists(csv);
        }
    }
}
