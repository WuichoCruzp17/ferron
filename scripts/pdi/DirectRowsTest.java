package ferron;

import com.google.gson.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class DirectRowsTest implements DirectRows.Sink {
    private final List<Object[]> output = new ArrayList<>();
    private int rejections;
    private boolean stop;

    public void put(Object[] row) { output.add(row); }
    public boolean stopped() { return stop; }
    public void rejected(long line, int column) {
        if (line != 43 || column != 3) throw new AssertionError("Rejected wrong field");
        rejections++;
    }

    private static void text(ByteBuffer b, String value) {
        byte[] data = value.getBytes(UTF_8);
        b.putInt(data.length).put(data);
    }

    // A large control frame followed by a small one exercises buffer shrinkage
    // without allocating a large fixture on disk or repeating the stream header.
    private static void mixedFrameSizes() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream stream = new DataOutputStream(bytes);
        stream.writeInt(0x46544231);
        byte[] header = "{\"positionalV1\":[]}".getBytes(UTF_8);
        byte[] report = "{\"report\":{}}".getBytes(UTF_8);
        byte[] padding = new byte[1024 * 1024];
        Arrays.fill(padding, (byte)' ');
        stream.writeInt(1 + header.length + padding.length);
        stream.writeByte(0);
        stream.write(header);
        stream.write(padding);
        stream.writeInt(1 + report.length);
        stream.writeByte(0);
        stream.write(report);
        Ferron.Responses frames = new TypedClient(0).open(new ByteArrayInputStream(bytes.toByteArray()));
        if (!frames.next().has("positionalV1") || !frames.next().has("report"))
            throw new AssertionError("Lost frame after buffer resize");
    }

    public static void main(String[] args) throws Exception {
        mixedFrameSizes();
        DirectRowsTest sink = new DirectRowsTest();
        String[] types = {"integer", "float", "boolean", "date", "string", "json", "vector", "string"};
        DateColumn[] dates = new DateColumn[types.length];
        dates[3] = DateColumn.from(JsonParser.parseString(
                "{\"format\":\"yyyy-MM-dd\",\"dataType\":\"date\",\"nullable\":true}").getAsJsonObject());
        DirectRows direct = new DirectRows(types, dates, sink);
        TypedClient decoder = new TypedClient(types.length, direct);
        ByteBuffer b = ByteBuffer.allocate(1024);
        b.putInt(0x46544231).putInt(0).put((byte)1);
        text(b, "{\"chunkId\":\"chunk-1\",\"sequence\":1,\"action\":\"API\"}");
        b.putInt(types.length).putInt(3);
        for (int i = 0; i < 3; i++) {
            b.putLong(42 + i);
            text(b, "rule");
            b.put((byte)3).putLong(123).put((byte)4).putDouble(2.5).put((byte)2);
            if (i == 2) b.put((byte)0);
            else text(b.put((byte)5), i == 0 ? "2024-02-29" : "2023-02-29");
            text(b.put((byte)5), "Jos\u00e9");
            text(b.put((byte)6), "{\"x\":1}");
            text(b.put((byte)6), "[1,2]");
            b.put((byte)0);
        }
        b.putInt(4, b.position() - 8);
        byte[] frame = Arrays.copyOf(b.array(), b.position());
        Ferron.Chunk chunk = new Ferron.Chunk("chunk-1", 1, "API", new JsonArray());
        byte[] broken = frame.clone();
        broken[broken.length - 1] = 99;
        try {
            decoder.open(new ByteArrayInputStream(broken)).next();
            throw new AssertionError("Corrupt last row accepted");
        } catch (IOException expected) {
            if (!sink.output.isEmpty()) throw new AssertionError("Partial delivery");
        }
        decoder.open(new ByteArrayInputStream(frame)).next();
        if (direct.dispatch(chunk) != 2 || sink.rejections != 1) throw new AssertionError("Counts");
        Object[] expected = {123L, 2.5, true, java.sql.Date.valueOf("2024-02-29"), "Jos\u00e9",
                "{\"x\":1}", "[1,2]", null, "chunk-1", 1L, "API", 42L, "rule"};
        if (!Arrays.equals(expected, sink.output.get(0))) throw new AssertionError(Arrays.toString(sink.output.get(0)));
        expected[3] = null;
        expected[11] = 44L;
        if (!Arrays.equals(expected, sink.output.get(1))) throw new AssertionError("Nullable date");
        sink.stop = true;
        decoder.open(new ByteArrayInputStream(frame)).next();
        try {
            direct.dispatch(chunk);
            throw new AssertionError("Ignored cancellation");
        } catch (InterruptedException expectedStop) {
            if (sink.output.size() != 2) throw new AssertionError("Delivered after stop");
        }
        System.out.println("Direct row checks passed");
    }
}
