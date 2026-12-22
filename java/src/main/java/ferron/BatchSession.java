package ferron;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.Objects;

/** One configuration, followed by one acknowledgement per dispatched batch. */
final class BatchSession {
    interface Launcher {
        Connection open() throws IOException;
    }

    interface Connection extends AutoCloseable {
        void send(JsonObject request) throws IOException;
        JsonObject receive() throws IOException;
        void awaitSuccess() throws IOException, InterruptedException;
        @Override void close() throws IOException;
    }

    private BatchSession() {}

    static JsonObject execute(JsonObject options, Ferron.Dispatcher dispatcher,
                              BatchRows rows, Launcher launcher) throws IOException, InterruptedException {
        Objects.requireNonNull(dispatcher);
        JsonObject config = BatchConfiguration.prepare(options);
        try (Connection worker = launcher.open()) {
            worker.send(config);
            rows.readHeader(worker::receive, config);
            while (true) {
                JsonObject response = worker.receive();
                if (response.has("report")) {
                    worker.awaitSuccess();
                    return response.getAsJsonObject("report");
                }
                Ferron.Chunk chunk = rows.decode(response.getAsJsonObject("work"));
                worker.send(Acknowledgement.complete(chunk, dispatcher));
            }
        }
    }
}
