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
                    report = Ferron.executeBatch(worker, csv, config, chunk -> {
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
        System.out.println("Shared Java contract passed");
    }
}
