import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.NativeBatch;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class NativeTest {
    static void released() {
        if (NativeBatch.activeSessions() != 0) throw new AssertionError("Live Rust session");
    }

    static long directBytes() {
        return ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(pool -> pool.getName().equals("direct"))
                .mapToLong(BufferPoolMXBean::getMemoryUsed).sum();
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get("tests/contract");
        Path csv = root.resolve("input.csv");
        JsonObject config = JsonParser.parseString(new String(
                Files.readAllBytes(root.resolve("config.json")), UTF_8)).getAsJsonObject();
        ContractTest.verifyCases(NativeBatch::run);
        ContractTest.verifyEquivalence(Paths.get(args[0]), NativeBatch::run);
        released();
        try {
            NativeBatch.run(csv, config, chunk -> { throw new InterruptedException("stop"); });
            throw new AssertionError("Lost interrupt");
        } catch (InterruptedException expected) {
            released();
        }
        long before = directBytes();
        for (int i = 0; i < 2000; i++) {
            boolean fail = i % 2 == 1;
            JsonObject report = NativeBatch.run(csv, config, chunk -> {
                if (fail) throw new IllegalStateException("dispatcher error");
                return chunk.items().size();
            });
            String counter = fail ? "unknownCount" : "insertedCount";
            if (report.getAsJsonObject("metrics").get(counter).getAsInt() != 2) {
                throw new AssertionError(report);
            }
            released();
        }
        System.gc();
        Thread.sleep(200);
        System.out.println("JNI: 2000 sessions, direct bytes before/after GC " + before + "/" + directBytes());
        Path file = Files.createTempFile("ferron-native-", ".csv");
        try {
            JsonlBenchmark.generate(file, 100000, 8);
            config.addProperty("chunkSize", 1);
            JsonObject report = NativeBatch.run(file, config, chunk -> chunk.items().size());
            if (report.getAsJsonObject("metrics").get("chunksSucceeded").getAsInt() != 100000)
                throw new AssertionError(report);
            released();
        } finally {
            Files.deleteIfExists(file);
        }
        System.out.println("JNI: 100000 callbacks, no active session");
    }
}
