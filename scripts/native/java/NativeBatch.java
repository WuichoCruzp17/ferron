package ferron;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Objects;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Experimental in-process adapter. One private bridge per execution. */
public final class NativeBatch {
    static {
        System.loadLibrary("ferron_jni");
    }

    private final Ferron.Dispatcher dispatcher;
    private ByteBuffer buffer;
    private boolean rows;

    private NativeBatch(Ferron.Dispatcher dispatcher) {
        this.dispatcher = Objects.requireNonNull(dispatcher);
    }

    public static native long activeSessions();

    private native byte[] execute(String path, String config) throws IOException, InterruptedException;

    public static JsonObject run(Path path, JsonObject config, Ferron.Dispatcher dispatcher)
            throws IOException, InterruptedException {
        return run(path, config, dispatcher, false);
    }

    static JsonObject run(Path path, JsonObject config, Ferron.Dispatcher dispatcher, boolean rows)
            throws IOException, InterruptedException {
        NativeBatch bridge = new NativeBatch(dispatcher);
        bridge.rows = rows;
        JsonObject options = Ferron.configuration(config);
        byte[] report = bridge.execute(path.toAbsolutePath().toString(), options.toString());
        return JsonParser.parseString(new String(report, UTF_8)).getAsJsonObject();
    }

    // Called only by JNI. The writable buffer is never exposed to the dispatcher.
    private ByteBuffer reserve(int length) {
        if (buffer == null || buffer.capacity() < length) {
            buffer = ByteBuffer.allocateDirect(Math.max(8192, length));
        }
        buffer.clear();
        buffer.limit(length);
        return buffer;
    }

    private byte[] dispatch() throws InterruptedException {
        JsonObject work = JsonParser.parseString(UTF_8.decode(buffer).toString()).getAsJsonObject();
        Ferron.Chunk chunk = new Ferron.Chunk(work.get("chunkId").getAsString(),
                work.get("sequence").getAsLong(), work.get("action").getAsString(),
                work.getAsJsonArray(rows ? "rows" : "items"));
        return Ferron.complete(chunk, dispatcher).toString().getBytes(UTF_8);
    }
}
