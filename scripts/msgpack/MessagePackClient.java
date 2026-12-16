package ferron;

import com.google.gson.*;
import java.io.*;
import java.nio.file.Path;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;

// Experimental worker-to-client decoder. Only compiled by the benchmark.
public final class MessagePackClient implements Ferron.Decoder {
    private static final int MAX_FRAME = 64 * 1024 * 1024;
    private final boolean pdi;

    public MessagePackClient() { this(false); }
    MessagePackClient(boolean pdi) { this.pdi = pdi; }

    private long bytes;
    private byte[] buffer = new byte[0];

    public long bytes() { return bytes; }

    public JsonObject execute(Path worker, Path csv, JsonObject config, Ferron.Dispatcher dispatcher)
            throws IOException, InterruptedException {
        return execute(worker, csv, config, dispatcher, false);
    }

    public JsonObject execute(Path worker, Path csv, JsonObject config, Ferron.Dispatcher dispatcher,
            boolean prefetch) throws IOException, InterruptedException {
        return Ferron.run(worker, csv, config, flag(prefetch), dispatcher, this);
    }

    static String flag(boolean prefetch) {
        return prefetch ? "--msgpack-v1-prefetch" : "--msgpack-v1";
    }

    @Override
    public Ferron.Responses open(InputStream stream) throws IOException {
        DataInputStream input = new DataInputStream(new BufferedInputStream(stream));
        bytes = 0;
        buffer = new byte[0];
        return () -> {
            if (bytes == 0) {
                if (input.readInt() != 0x464d5031) throw new IOException("Expected FMP1");
                bytes = 4;
            }
            int length = input.readInt();
            if (length <= 0 || length > MAX_FRAME) throw new IOException("Invalid MessagePack length");
            if (buffer.length < length) buffer = new byte[length];
            input.readFully(buffer, 0, length);
            try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(buffer, 0, length)) {
                JsonElement value = decode(unpacker, 0);
                if (unpacker.hasNext() || !value.isJsonObject()) throw new IOException("Invalid frame");
                JsonObject message = value.getAsJsonObject();
                if (message.has("error")) throw new IOException(message.get("error").getAsString());
                if (!message.has("report")) bytes += 4L + length;
                return message;
            }
        };
    }

    private JsonElement decode(MessageUnpacker in, int depth) throws IOException {
        return decode(in, depth, false);
    }

    // Match PdiJson only for work.rows. Other arrays may contain arbitrary user data.
    private JsonArray rows(MessageUnpacker in) throws IOException {
        int count = in.unpackArrayHeader();
        JsonArray rows = new JsonArray();
        for (int i = 0; i < count; i++) {
            if (in.unpackArrayHeader() != 7) throw new IOException("Invalid positional row");
            JsonArray row = new JsonArray(7);
            for (int field = 0; field < 7; field++) {
                if (field == 1 || field == 4 || field == 5) {
                    row.add(decode(in, 4));
                } else {
                    in.skipValue();
                    row.add(JsonNull.INSTANCE);
                }
            }
            rows.add(row);
        }
        return rows;
    }

    private JsonElement decode(MessageUnpacker in, int depth, boolean work) throws IOException {
        if (depth > 256) throw new IOException("Excessive nesting");
        switch (in.getNextFormat().getValueType()) {
            case NIL:
                in.unpackNil();
                return JsonNull.INSTANCE;
            case BOOLEAN:
                return new JsonPrimitive(in.unpackBoolean());
            case INTEGER:
                return in.getNextFormat() == org.msgpack.core.MessageFormat.UINT64
                    ? new JsonPrimitive(in.unpackBigInteger()) : new JsonPrimitive(in.unpackLong());
            case FLOAT:
                return new JsonPrimitive(in.unpackDouble());
            case STRING:
                return new JsonPrimitive(in.unpackString());
            case ARRAY:
                int length = in.unpackArrayHeader();
                JsonArray array = new JsonArray();
                for (int i = 0; i < length; i++) array.add(decode(in, depth + 1));
                return array;
            case MAP:
                int size = in.unpackMapHeader();
                JsonObject map = new JsonObject();
                for (int i = 0; i < size; i++) {
                    String key = in.unpackString();
                    map.add(key, work && "rows".equals(key) ? rows(in)
                            : decode(in, depth + 1, pdi && depth == 0 && "work".equals(key)));
                }
                return map;
            default:
                throw new IOException("Unsupported MessagePack type");
        }
    }
}
