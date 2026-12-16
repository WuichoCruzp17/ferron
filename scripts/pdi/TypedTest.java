package ferron;

import com.google.gson.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class TypedTest {
    private static JsonArray run(Path worker, String suffix, boolean fail) throws Exception {
        boolean typed = suffix != null;
        Path root = Paths.get("tests/contract");
        JsonObject config = JsonParser.parseString(new String(
                Files.readAllBytes(root.resolve("config.json")), UTF_8)).getAsJsonObject();
        JsonArray result = new JsonArray();
        Ferron.Dispatcher dispatch = chunk -> {
            result.add(chunk.action());
            result.add(chunk.sequence());
            result.add(chunk.items());
            if (fail) throw new IOException("dispatcher failed");
            return chunk.items().size();
        };
        JsonObject report = Ferron.run(worker, root.resolve("input.csv"), config,
                typed ? "--typed-v1-prefetch" + suffix : "--positional-v1-prefetch", dispatch,
                typed ? new TypedClient(3) : PdiJson::open, p -> {}, true, false);
        if (result.size() != 3 || result.get(2).getAsJsonArray().size() != 2)
            throw new AssertionError(result);
        result.add(report.get("status"));
        result.add(report.get("metrics"));
        return result;
    }

    private static void reject(byte[] data) throws IOException {
        try {
            new TypedClient(1).open(new ByteArrayInputStream(data)).next();
            throw new AssertionError("Accepted invalid frame");
        } catch (IOException expected) {
            // No dispatch on invalid frames.
        }
    }

    public static void main(String[] args) throws Exception {
        for (boolean fail : new boolean[]{false, true}) {
            JsonArray expected = run(Paths.get(args[0]), null, fail);
            for (String suffix : new String[]{"", "-2", "-4"}) {
                JsonArray actual = run(Paths.get(args[1]), suffix, fail);
                if (!expected.equals(actual)) throw new AssertionError(expected + " != " + actual);
            }
        }
        ByteBuffer frame = ByteBuffer.allocate(64);
        frame.putInt(0x46544231).putInt(0).put((byte)1).putInt(2).put("{}".getBytes(UTF_8));
        int width = frame.position();
        frame.putInt(1).putInt(1).putLong(42).putInt(-1).put((byte)3).putLong(Long.MIN_VALUE);
        frame.putInt(4, frame.position() - 8);
        byte[] bytes = java.util.Arrays.copyOf(frame.array(), frame.position());
        JsonArray row = new TypedClient(1).open(new ByteArrayInputStream(bytes)).next()
                .getAsJsonObject("work").getAsJsonArray("rows").get(0).getAsJsonArray();
        if (row.get(5).getAsJsonArray().get(0).getAsLong() != Long.MIN_VALUE)
            throw new AssertionError(row);
        reject(java.util.Arrays.copyOf(bytes, bytes.length - 1));
        ByteBuffer b = ByteBuffer.wrap(bytes);
        b.putInt(width, 2);
        reject(bytes);
        b.putInt(width, 1);
        b.put(bytes.length - 9, (byte)99);
        reject(bytes);
        b.putInt(4, 67108865);
        reject(bytes);
        System.out.println("FTB1 equivalence and frame tests passed");
    }
}
