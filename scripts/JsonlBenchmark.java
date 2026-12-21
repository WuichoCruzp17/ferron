import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ferron.Ferron;
import java.io.BufferedWriter;
import java.lang.management.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public class JsonlBenchmark {
    private static long gcMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
            .mapToLong(GarbageCollectorMXBean::getCollectionTime).sum();
    }

    public static void main(String[] args) throws Exception {
        Ferron.Format format = args.length > 1 ? Ferron.Format.valueOf(args[1]) : Ferron.Format.OBJECTS;
        Path worker = Paths.get(args[0]);
        run((csv, config) -> Ferron.executeBatch(worker, csv, config, format, chunk -> chunk.items().size()));
    }

    interface Runner {
        JsonObject execute(Path csv, JsonObject config) throws Exception;
    }

    static final String COLUMNS = "rows,noteBytes,chunkSize,seconds,rowsPerSecond,jvmCpuSeconds,peakHeapPoolMiB,jvmGcMs";

    static JsonObject config() throws Exception {
        return JsonParser.parseString(new String(
            Files.readAllBytes(Paths.get("tests/contract/config.json")), UTF_8)).getAsJsonObject();
    }

    static void generate(Path csv, int rows, int width) throws Exception {
        String suffix = ",Customer," + String.join("", Collections.nCopies(width, "x")) + "\n";
        try (BufferedWriter out = Files.newBufferedWriter(csv, UTF_8)) {
            out.write("id,name,note\n");
            for (int i = 1; i <= rows; i++) {
                out.write(Integer.toString(i));
                out.write(suffix);
            }
        }
    }

    static String measure(Runner runner, Path csv, JsonObject config, int rows, int width, int size)
            throws Exception {
        com.sun.management.OperatingSystemMXBean os =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        config.addProperty("chunkSize", size);
        System.gc();
        List<MemoryPoolMXBean> pools = ManagementFactory.getMemoryPoolMXBeans();
        pools.forEach(MemoryPoolMXBean::resetPeakUsage);
        long gc = gcMillis();
        long cpu = os.getProcessCpuTime();
        long start = System.nanoTime();
        JsonObject report = runner.execute(csv, config);
        double seconds = (System.nanoTime() - start) / 1e9;
        double cpuSeconds = (os.getProcessCpuTime() - cpu) / 1e9;
        long elapsedGc = gcMillis() - gc;
        long peak = pools.stream().filter(p -> p.getType() == MemoryType.HEAP)
            .mapToLong(p -> p.getPeakUsage().getUsed()).sum();
        if (!"COMPLETED".equals(report.get("status").getAsString())
            || report.getAsJsonObject("metrics").get("insertedCount").getAsInt() != rows)
            throw new IllegalStateException(report.toString());
        return String.format(Locale.ROOT, "%d,%d,%d,%.3f,%.0f,%.3f,%.1f,%d",
            rows, width, size, seconds, rows / seconds, cpuSeconds, peak / 1048576.0, elapsedGc);
    }

    static void run(Runner runner) throws Exception {
        run(runner, () -> "", "");
    }

    static void run(Runner runner, java.util.function.Supplier<String> extra, String suffix) throws Exception {
        JsonObject config = config();
        System.out.println(COLUMNS + suffix);
        for (int rows : new int[]{100000, 1000000, 10000000}) {
            for (int width : new int[]{8, 128}) {
                Path csv = Files.createTempFile("ferron-bench-", ".csv");
                try {
                    generate(csv, rows, width);
                    for (int size : new int[]{100, 1000}) {
                        System.out.println(measure(runner, csv, config, rows, width, size) + extra.get());
                    }
                } finally {
                    Files.deleteIfExists(csv);
                }
            }
        }
    }
}
