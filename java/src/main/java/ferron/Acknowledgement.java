package ferron;

import com.google.gson.JsonObject;
import ferron.Ferron.Chunk;
import ferron.Ferron.Dispatcher;

final class Acknowledgement {
    private Acknowledgement() {}

    static JsonObject complete(Chunk chunk, Dispatcher dispatcher) throws InterruptedException {
        JsonObject reply = new JsonObject();
        reply.addProperty("chunkId", chunk.chunkId());
        reply.addProperty("started", true);
        try {
            long count = dispatcher.dispatch(chunk);
            if (count < 0) throw new IllegalArgumentException("Negative dispatcher count");
            reply.addProperty("succeeded", true);
            reply.addProperty("API".equals(chunk.action()) ? "resultCount" : "affectedRows", count);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception failure) {
            reply.addProperty("succeeded", false);
            JsonObject error = new JsonObject();
            error.addProperty("code", "JAVA_DISPATCH_ERROR");
            error.addProperty("message", failure.toString());
            reply.add("error", error);
        }
        return reply;
    }
}
