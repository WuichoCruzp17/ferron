package ferron.pentaho.output;

import java.lang.management.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.StepInterface;

final class PostgresLengthBenchmark {
    private static final int ROWS = 250000;
    private static final String[] CASES = {"off","clean","reject1","reject10","route10"};

    private static long gcMillis() {
        long total = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans())
            total += Math.max(0, gc.getCollectionTime());
        return total;
    }

    static void run(Statement sql, Path dir, String url, String template, String ddl) throws Exception {
        sql.execute(ddl.replace("varchar(3)", "varchar(64)").replace("company text", "company varchar(64)"));
        Path report = dir.resolve("length-performance.csv");
        Files.write(report, Collections.singletonList("round,mode,scenario,received,written,rejected,routed,elapsed_ms,rows_s,peak_heap_bytes,gc_ms"), UTF_8);
        for (int round = 0; round <= 3; round++) {
            for (int j = 0; j < (round == 0 ? 1 : CASES.length); j++) {
                int index = round == 2 ? CASES.length - 1 - j : round == 3 ? (j + 2) % CASES.length : j;
                for (int k = 0; k < 2; k++)
                    trial(sql, dir, url, template, report, round, (j+k+round)%2 == 1, CASES[index]);
            }
        }
    }

    private static void trial(Statement sql, Path dir, String url, String template, Path report,
                              int round, boolean copy, String scenario) throws Exception {
        boolean route = scenario.equals("route10");
        int percent = scenario.endsWith("10") ? 10 : scenario.equals("reject1") ? 1 : 0;
        int rejected = ROWS * percent / 100;
        String options = "<type>FerronOutput</type><ferron_write_mode>" + (copy ? "BULK" : "BATCH")
                + "</ferron_write_mode><ferron_length_validation><enabled>" + (scenario.equals("off") ? "N" : "Y")
                + "</enabled><target>first_name</target><target>last_name</target><target>company</target>"
                + "</ferron_length_validation>";
        if (copy) options += "<ferron_stream_commit>0</ferron_stream_commit><ferron_binary_copy>Y</ferron_binary_copy>";
        String xml = template.replace("<type>TableOutput</type>", options)
                .replace("ferron_customers_stage", "length_items").replace("\"chunkSize\": 500", "\"chunkSize\": 800")
                .replace("${FERRON_CUSTOMERS_CSV}", "${Internal.Transformation.Filename.Directory}/sample-" + percent + ".csv");
        TransMeta meta = new TransMeta(Files.write(dir.resolve("perf.ktr"), xml.getBytes(UTF_8)).toString());
        String actual = meta.environmentSubstitute(meta.getDatabase(0).getURL());
        if (meta.nrDatabases()!=1 || meta.nrSteps()!=2 || !(actual.equals(url) || actual.startsWith(url+"?")))
            throw new AssertionError("Wrong endpoint");
        if (route) PostgresLengthTest.route(meta);
        sql.execute("TRUNCATE public.length_items");
        Trans run = new Trans(meta);
        AtomicLong peak = new AtomicLong();
        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
        long elapsed, gc;
        try {
            sampler.scheduleAtFixedRate(() -> {
                Runtime vm = Runtime.getRuntime();
                peak.accumulateAndGet(vm.totalMemory()-vm.freeMemory(), Math::max);
            }, 0, 25, TimeUnit.MILLISECONDS);
            long before = gcMillis();
            long start = System.nanoTime();
            run.execute(null);
            run.waitUntilFinished();
            elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);
            gc = gcMillis()-before;
        } finally {
            sampler.shutdownNow();
        }
        StepInterface writer = run.findRunThread("Write customers");
        long routed = route ? run.findRunThread("Errors").getLinesRead() : 0;
        if (run.getErrors()!=0 || writer.getLinesRead()!=ROWS || writer.getLinesRejected()!=rejected
                || writer.getLinesOutput()!=ROWS-rejected || routed!=(route ? rejected : 0))
            throw new AssertionError("Unexpected counters " + scenario);
        if (round == 0 && !copy) {
            sql.execute("CREATE TEMP TABLE baseline AS SELECT * FROM public.length_items");
            sql.execute("ALTER TABLE baseline ADD PRIMARY KEY (source_index)");
            sql.execute("ANALYZE baseline");
        }
        String predicate = percent == 0 ? "true" : "source_index % " + (100/percent) + " <> 0";
        try (ResultSet rs = sql.executeQuery("SELECT count(*), count(*) FILTER (WHERE b.source_index IS NULL OR "
                + "ROW(a.*) IS DISTINCT FROM ROW(b.*)) FROM public.length_items a LEFT JOIN "
                + "(SELECT * FROM baseline WHERE " + predicate + ") b ON a.source_index=b.source_index")) {
            if (!rs.next() || rs.getInt(1)!=ROWS-rejected || rs.getInt(2)!=0) throw new AssertionError("Content mismatch");
        }
        String record = round + "," + (copy ? "COPY" : "BATCH") + "," + scenario + "," + ROWS + ","
                + writer.getLinesOutput() + "," + rejected + "," + routed + "," + elapsed + ","
                + Math.round(ROWS*1000.0/elapsed) + "," + peak.get() + "," + gc;
        if (round > 0) Files.write(report, Collections.singletonList(record), UTF_8, StandardOpenOption.APPEND);
        System.out.println("PERF " + record);
    }
}
