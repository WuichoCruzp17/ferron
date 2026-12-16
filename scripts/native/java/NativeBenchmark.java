import com.google.gson.JsonObject;
import ferron.Ferron;
import ferron.NativeBatch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

public class NativeBenchmark {
    public static void main(String[] args) throws Exception {
        Path worker = Paths.get(args[0]);
        JsonObject config = JsonlBenchmark.config();
        config.addProperty("chunkSize", 1000);
        Ferron.Dispatcher count = chunk -> chunk.items().size();
        JsonlBenchmark.Runner[] runners = {
            (csv, cfg) -> Ferron.executeBatch(worker, csv, cfg, count),
            (csv, cfg) -> NativeBatch.run(csv, cfg, count)
        };
        System.out.println("language,rows,round,transport,seconds");
        Path file = Files.createTempFile("native-compare-", ".csv");
        try {
            for (int rows : new int[]{1000, 1000000}) {
                JsonlBenchmark.generate(file, rows, 8);
                for (int round = 0; round < 4; round++) {
                    for (int i = 0; i < 2; i++) {
                        int index = (round + i) % 2;
                        long start = System.nanoTime();
                        JsonObject report = runners[index].execute(file, config);
                        double seconds = (System.nanoTime() - start) / 1e9;
                        if (!"COMPLETED".equals(report.get("status").getAsString())
                                || report.getAsJsonObject("metrics").get("insertedCount").getAsInt() != rows)
                            throw new AssertionError(report);
                        if (round > 0) System.out.printf(Locale.ROOT, "Java,%d,%d,%s,%.6f%n",
                            rows, round, index == 0 ? "worker" : "JNI", seconds);
                    }
                }
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }
}
