package ferron;

import com.google.gson.*;
import java.io.*;
import java.nio.*;
import static java.nio.charset.StandardCharsets.UTF_8;

// FTB1 decoder. The benchmark can also request positional Gson rows.
final class TypedClient implements Ferron.Decoder {
    private final int width;

    private final DirectRows direct;

    TypedClient(int width) { this(width, null); }

    TypedClient(int width, DirectRows direct) {
        this.width = width;
        this.direct = direct;
    }

    public Ferron.Responses open(InputStream stream) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(stream));
        return new Ferron.Responses() {
            byte[] data;
            boolean headerRead;
            public JsonObject next() throws IOException {
                // The worker waits for configuration before writing the header.
                if (!headerRead) {
                    if (in.readInt() != 0x46544231) throw new IOException("Expected FTB1");
                    headerRead = true;
                }
                int length = in.readInt();
                if (length < 2 || length > 64 * 1024 * 1024) throw new IOException("Invalid frame length");
                // Reuse ordinary buffers, but release an oversized frame once smaller batches resume.
                if (data == null || data.length < length || (data.length > 1024 * 1024 && length < data.length / 4))
                    data = new byte[length];
                in.readFully(data, 0, length);
                try {
                    ByteBuffer b = ByteBuffer.wrap(data, 0, length);
                    int kind = b.get();
                    if (kind == 0) {
                        JsonObject message = JsonParser.parseString(string(b, b.remaining())).getAsJsonObject();
                        if (message.has("error")) throw new IOException(message.get("error").getAsString());
                        if (!message.has("report") && !message.has("positionalV1"))
                            throw new IOException("Unexpected control message");
                        return message;
                    }
                    if (kind != 1) throw new IOException("Unknown frame");
                    JsonObject work = JsonParser.parseString(string(b, b.getInt())).getAsJsonObject();
                    if (b.getInt() != width) throw new IOException("Wrong column count");
                    int count = b.getInt();
                    if (count <= 0 || count > b.remaining() / (12L + width))
                        throw new IOException("Invalid row count");
                    if (direct != null) {
                        direct.decode(b, count);
                        // The shared control loop calls direct.dispatch for this chunk.
                        work.add("rows", new JsonArray());
                        JsonObject message = new JsonObject();
                        message.add("work", work);
                        return message;
                    }
                    JsonArray rows = new JsonArray(count);
                    for (int i = 0; i < count; i++) {
                        JsonArray row = new JsonArray(7);
                        row.add(JsonNull.INSTANCE);
                        row.add(b.getLong());
                        row.add(JsonNull.INSTANCE);
                        row.add(JsonNull.INSTANCE);
                        int size = b.getInt();
                        row.add(size == -1 ? null : string(b, size));
                        JsonArray values = new JsonArray(width);
                        for (int j = 0; j < width; j++) {
                            switch (b.get()) {
                                case 0: values.add(JsonNull.INSTANCE); break;
                                case 1: values.add(false); break;
                                case 2: values.add(true); break;
                                case 3: values.add(b.getLong()); break;
                                case 4: values.add(b.getDouble()); break;
                                case 5: values.add(string(b, b.getInt())); break;
                                case 6: values.add(JsonParser.parseString(string(b, b.getInt()))); break;
                                default: throw new IOException("Unknown cell type");
                            }
                        }
                        row.add(values);
                        row.add(JsonNull.INSTANCE);
                        rows.add(row);
                    }
                    if (b.hasRemaining()) throw new IOException("Trailing frame data");
                    work.add("rows", rows);
                    JsonObject message = new JsonObject();
                    message.add("work", work);
                    return message;
                } catch (BufferUnderflowException | JsonParseException | IllegalStateException ex) {
                    throw new IOException("Invalid FTB1 frame", ex);
                }
            }
        };
    }

    static String string(ByteBuffer b, int size) throws IOException {
        if (size < 0 || size > b.remaining()) throw new IOException("Invalid string length");
        String s = new String(b.array(), b.position(), size, UTF_8);
        b.position(b.position() + size);
        return s;
    }
}
