package ferron;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.function.Consumer;

// Built only in the isolated benchmark plugin.
final class BenchmarkTransport {
    static JsonObject executeTrackedRows(Path worker, Path csv, JsonObject config,
            Ferron.Dispatcher dispatcher, Consumer<Process> started, Ferron.Decoder decoder, boolean prefetch, boolean profile)
            throws Exception {
        String mode = System.getProperty("bench.transport");
        System.out.println("Ferron benchmark transport=" + mode + " prefetch=" + prefetch);
        switch (mode) {
            case "typed":
            case "typed-2":
            case "typed-4":
                if (!prefetch) throw new IllegalArgumentException("Typed mode requires prefetch");
                int width = config.getAsJsonObject("schema").getAsJsonArray("columns").size();
                return Ferron.run(worker.resolveSibling("ferron-msgpack.exe"), csv, config,
                        "--typed-v1-prefetch" + mode.substring("typed".length()), dispatcher, new TypedClient(width), started, true, false);
            case "json":
                return Ferron.executeTrackedRows(worker, csv, config, dispatcher, started, decoder, prefetch, profile);
            case "msgpack":
            case "msgpack-pdi":
                return Ferron.run(worker.resolveSibling("ferron-msgpack.exe"), csv, config,
                        MessagePackClient.flag(prefetch), dispatcher,
                        new MessagePackClient(mode.equals("msgpack-pdi")), started, true, false);
            case "jni":
                JsonObject report = NativeBatch.run(csv, config, dispatcher, true);
                if (NativeBatch.activeSessions() != 0) throw new AssertionError("Live session");
                return report;
            default: throw new IllegalArgumentException(mode);
        }
    }
}
