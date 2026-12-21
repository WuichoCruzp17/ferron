import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.sql.*;
import java.util.Base64;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.trans.*;

// Run only against the disposable loopback cluster started by postgres.ps1.
public class PostgresBench {
    private static final Path EXAMPLES = Paths.get("pentaho/example/postgres");
    private static String read(String file) throws IOException {
        return new String(Files.readAllBytes(EXAMPLES.resolve(file)), UTF_8);
    }

    private static String digest(Connection db, String table, long expected) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new DigestOutputStream(new OutputStream() {
                    public void write(int b) {}
                    public void write(byte[] b, int off, int len) {}
                }, sha)));
        db.setAutoCommit(false);
        long rows = 0;
        try (Statement query = db.createStatement()) {
            query.setFetchSize(4096);
            try (ResultSet r = query.executeQuery("SELECT * FROM public." + table + " ORDER BY source_index")) {
                while (r.next()) {
                    for (int i = 1; i <= 12; i++) {
                        if (i == 1) out.writeLong(r.getLong(i));
                        else if (i == 11) out.writeLong(r.getDate(i).getTime());
                        else out.writeUTF(r.getString(i));
                    }
                    rows++;
                }
            }
        }
        db.commit();
        out.close();
        if (rows != expected) throw new AssertionError("Stored rows " + rows);
        return Base64.getEncoder().encodeToString(sha.digest());
    }

    private static final class Probe {
        final PreparedStatement lookup;
        final java.util.List<String> samples = new java.util.concurrent.CopyOnWriteArrayList<>();
        final Path path;
        int key;

        Probe(Connection db, Path path) throws SQLException {
            this.path = path;
            try (Statement s = db.createStatement()) {
                s.execute("CREATE TEMP TABLE probe AS SELECT i, md5(i::text) v FROM generate_series(1,10000) i");
                s.execute("CREATE UNIQUE INDEX ON probe(i)");
                s.execute("ANALYZE probe");
            }
            lookup = db.prepareStatement("SELECT v FROM probe WHERE i=?");
            for (int i=0; i<20; i++) measure("warmup");
            samples.clear();
            samples.add("phase,ms,latency_us");
        }

        void measure(String phase) throws SQLException {
            long start = System.nanoTime();
            lookup.setInt(1, 1 + (key++ * 997) % 10000);
            try (ResultSet r = lookup.executeQuery()) {
                if (!r.next() || r.getString(1).length() != 32) throw new SQLException("Lookup failed");
            }
            long us = (System.nanoTime() - start) / 1000;
            samples.add(phase + "," + System.currentTimeMillis() + "," + us);
        }
    }

    // The benchmark connection is idle while PDI uses its own connection.
    private static final class CopySampler implements AutoCloseable {
        private final java.util.concurrent.ScheduledExecutorService timer =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        private final java.util.Map<String,Integer> counts = new java.util.TreeMap<>();
        private final Connection observer;
        private final String lsn;
        private final long gcStart = gcMillis();
        private long peakHeap;
        private volatile SQLException failure;

        private static long gcMillis() {
            long ms = 0;
            for (java.lang.management.GarbageCollectorMXBean bean :
                    java.lang.management.ManagementFactory.getGarbageCollectorMXBeans())
                ms += Math.max(0, bean.getCollectionTime());
            return ms;
        }

        CopySampler(Connection observer, String table, Probe probe) throws SQLException {
            this.observer = observer;
            try (Statement s = observer.createStatement();
                 ResultSet r = s.executeQuery("SELECT pg_current_wal_insert_lsn()")) {
                r.next();
                lsn = r.getString(1);
            }
            String sql = "SELECT coalesce(a.wait_event_type || '_' || a.wait_event,'NoWait') " +
                    "FROM pg_stat_progress_copy p JOIN pg_stat_activity a USING(pid) " +
                    "WHERE p.relid='public." + table + "'::regclass";
            if (Integer.getInteger("bench.sendLimit", 0) > 0)
                sql = "SELECT coalesce(wait_event_type || '_' || wait_event,'NoWait') FROM pg_stat_activity "
                        + "WHERE datname=current_database() AND backend_type='client backend' AND pid<>pg_backend_pid()";
            final String sampleSql = sql;
            timer.scheduleWithFixedDelay(() -> {
                Runtime vm = Runtime.getRuntime();
                peakHeap = Math.max(peakHeap, vm.totalMemory() - vm.freeMemory());
                try (Statement s = observer.createStatement()) {
                    if (probe != null) {
                        probe.measure("load");
                        try (ResultSet r = s.executeQuery("SELECT count(*) FROM pg_stat_activity WHERE cardinality(pg_blocking_pids(pid)) > 0")) {
                            r.next();
                            counts.merge("blockedSessions", r.getInt(1), Integer::sum);
                            if (Boolean.getBoolean("bench.stress")) {
                                counts.merge("observations", 1, Integer::sum);
                                counts.merge("withBlockers", r.getInt(1) > 0 ? 1 : 0, Integer::sum);
                            }
                        }
                    }
                    try (ResultSet r = s.executeQuery(sampleSql)) {
                        while (r.next()) counts.merge(r.getString(1), 1, Integer::sum);
                    }
                } catch (SQLException e) { failure = e; }
            }, 0, 100, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        @Override public void close() throws Exception {
            timer.shutdown();
            if (!timer.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS))
                throw new AssertionError("Sampler did not stop");
            if (failure != null) throw failure;
            try (PreparedStatement s = observer.prepareStatement(
                    "SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(), ?::pg_lsn)")) {
                s.setString(1, lsn);
                try (ResultSet r = s.executeQuery()) {
                    r.next();
                    System.out.println("SERVER walBytes=" + r.getLong(1) + " gcMs=" + (gcMillis()-gcStart)
                            + " peakHeapBytes=" + peakHeap + " samples=" + counts);
                }
            }
        }
    }

    // All isolated cases get the same trigger. Only the chosen factor adds work.
    private static final class Stress implements AutoCloseable {
        private final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(3);
        private final java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(3);
        private final java.util.List<java.util.concurrent.Future<Integer>> workers = new java.util.ArrayList<>();
        private volatile boolean stop;

        Stress(Statement stmt, String url, String table) throws Exception {
            String scenario = System.getProperty("bench.scenario", "combined");
            boolean latency = scenario.equals("combined") || scenario.equals("latency");
            boolean contention = scenario.equals("combined") || scenario.equals("contention");
            String delay;
            switch (scenario) {
                case "ramp": delay = "greatest(0, NEW.source_index / 10000 - 6) * 0.020"; break;
                case "shock": delay = "CASE WHEN NEW.source_index > 60000 THEN 0.35 ELSE 0 END"; break;
                case "recovery": delay = "CASE WHEN NEW.source_index BETWEEN 70000 AND 120000 THEN 0.35 ELSE 0 END"; break;
                case "baseline": case "heap": case "contention": delay = null; break;
                default:
                    if (!latency) throw new IllegalArgumentException("Unknown stress scenario");
                    delay = "(NEW.source_index / 10000 % 4) * 0.020";
            }
            stmt.execute("CREATE OR REPLACE FUNCTION bench_delay() RETURNS trigger LANGUAGE plpgsql AS $$ "
                    + "BEGIN " + (contention ? "PERFORM pg_advisory_xact_lock(2317); " : "")
                    + (delay == null ? "" : "PERFORM pg_sleep(" + delay + "); ")
                    + "RETURN NEW; END $$");
            stmt.execute("CREATE TRIGGER delay_insert BEFORE INSERT ON public." + table
                    + " FOR EACH ROW WHEN (NEW.source_index % 10000 = 0) EXECUTE FUNCTION bench_delay()");
            if (!contention) return;
            try {
                for (int i = 0; i < 3; i++) workers.add(pool.submit(() -> {
                    int calls = 0;
                    try (Connection c = DriverManager.getConnection(url, System.getenv("FERRON_PG_USER"),
                            System.getenv("FERRON_PG_PASSWORD")); Statement st = c.createStatement()) {
                        st.setQueryTimeout(10);
                        long deadline = System.nanoTime() + 300_000_000_000L;
                        while (!stop && System.nanoTime() < deadline) {
                            try (ResultSet rs = st.executeQuery("SELECT pg_advisory_xact_lock(2317), pg_sleep(0.008)")) {
                                if (!rs.next()) throw new SQLException("Missing stress result");
                            }
                            if (++calls == 1) ready.countDown();
                        }
                        if (!stop) throw new SQLException("Stress deadline exceeded");
                    }
                    return calls;
                }));
                if (!ready.await(15, java.util.concurrent.TimeUnit.SECONDS))
                    throw new SQLException("Stress startup failed");
            } catch (Exception failure) {
                stop = true;
                pool.shutdownNow();
                throw failure;
            }
        }

        @Override public void close() throws Exception {
            stop = true;
            pool.shutdown();
            if (!pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)) {
                pool.shutdownNow();
                throw new SQLException("Stress clients did not stop");
            }
            int total = 0;
            for (java.util.concurrent.Future<Integer> worker : workers) total += worker.get();
            System.out.println("STRESS clients=" + workers.size() + " queries=" + total);
        }
    }

    private static long walPosition(Statement stmt) throws SQLException {
        try (ResultSet result = stmt.executeQuery(
                "SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(), '0/0')")) {
            if (!result.next()) throw new SQLException("Missing WAL position");
            return result.getLong(1);
        }
    }

    static void run(String[] args) throws Exception {
        String mode = args[0];
        if (!mode.matches("buffered|duplicate|cancel|invaliddate|copy|(?:batch|rewrite|bulk|ferron|stream|window|jdbc)_(?:800|1000|10000)")) throw new IllegalArgumentException(mode);
        boolean rollbackTest = mode.equals("cancel") || mode.equals("duplicate") || mode.equals("invaliddate");
        int sendLimit = Integer.getInteger("bench.sendLimit", 0);
        boolean split = sendLimit > 0;
        boolean phase2311 = Boolean.getBoolean("bench.phase2311");
        boolean jdbc = mode.startsWith("jdbc_");
        boolean phase26 = Boolean.getBoolean("bench.phase26");
        boolean plugin = phase26 && !mode.startsWith("rewrite");
        boolean buffered = mode.equals("buffered") || (rollbackTest && !phase26);
        boolean copy = mode.equals("copy") || buffered;
        boolean rewrite = split || mode.startsWith("rewrite") || mode.startsWith("ferron");
        String port = System.getenv("FERRON_PG_PORT");
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        if (!port.matches("[0-9]{5}") || !"127.0.0.1".equals(System.getenv("FERRON_PG_HOST"))
                || !"postgres".equals(System.getenv("FERRON_PG_DATABASE"))) throw new AssertionError("Local only");
        long expected = Long.parseLong(args[1]);
        String run = args[4];
        if (!run.matches("[1-9][0-9]*")) throw new IllegalArgumentException("Invalid run");
        String table = "bench_" + mode + "_" + run;
        for (String key : new String[]{"FERRON_PG_HOST","FERRON_PG_PORT","FERRON_PG_DATABASE",
                "FERRON_PG_USER","FERRON_PG_PASSWORD","FERRON_CUSTOMERS_CSV"}) {
            System.setProperty(key, System.getenv(key));
        }
        if (rollbackTest) {
            // Force at least one flush before the bad final record.
            Path fixture = Paths.get(args[2], mode + ".csv");
            try (BufferedWriter out = Files.newBufferedWriter(fixture, UTF_8)) {
                out.write("Index,Customer Id,First Name,Last Name,Company,City,Country,Phone 1,Phone 2,Email,Subscription Date,Website\n");
                for (int i = 1; i <= 4001; i++) {
                    int key = i == 4001 && mode.equals("duplicate") ? 1 : i;
                    String date = i == 4001 && mode.equals("invaliddate") ? "2025-02-29" : "2024-02-29";
                    out.write(key + ",C" + i + ",Ada,Lee,Acme,City,MX,111,222,example@example.org," + date + ",example.org\n");
                }
            }
            System.setProperty("FERRON_CUSTOMERS_CSV", fixture.toString());
        }
        KettleEnvironment.init();
        String xml = (copy ? read(buffered ? "CustomersBufferedCopy.ktr" : "CustomersCopy.ktr")
                : new String(Files.readAllBytes(Paths.get("pentaho/ferron-output/src/test/resources/CustomersBatch.ktr")), UTF_8))
                .replace("ferron_customers_stage", table);
        if (Boolean.getBoolean("bench.phase21")) {
            xml = xml.replace("\"chunkSize\": 500", "\"chunkSize\": 650");
            if (!xml.contains("\"chunkSize\": 650") || !xml.contains("<binary>Y</binary>")
                    || !xml.contains("<prefetch>Y</prefetch>"))
                throw new AssertionError("Expected FTB1, prefetch and chunks of 650");
        }
        if (phase2311) xml = xml.replace("\"chunkSize\": 650", "\"chunkSize\": 800");
        if (Boolean.getBoolean("bench.phase2315")) {
            String strategy = System.getProperty("bench.strategy");
            String flag = Boolean.getBoolean("bench.adaptive") ? "Y" : "N";
            xml = xml.replace("<type>TableOutput</type>", "<type>TableOutput</type>"
                    + "<ferron_adaptive_batches>" + flag + "</ferron_adaptive_batches>"
                    + (strategy == null ? "" : "<ferron_adaptive_strategy>" + strategy + "</ferron_adaptive_strategy>"));
        }
        boolean truncate = plugin && Boolean.getBoolean("bench.truncate");
        if (truncate) {
            xml = xml.replace("<truncate>N</truncate>", "<truncate>Y</truncate>");
        }
        if (plugin) {
            String strategy = jdbc ? "JDBC" : rewrite ? "BATCH" : rollbackTest || phase2311 ? "BULK" : "AUTO";
            xml = xml.replace("<type>TableOutput</type>",
                    "<type>FerronOutput</type><ferron_write_mode>" + strategy + "</ferron_write_mode>");
            if (Boolean.getBoolean("bench.phase261") && !rewrite && !jdbc) {
                String interval = mode.startsWith("window") ? "100000" : "0";
                if (truncate && mode.startsWith("window")) interval = "2";
                xml = xml.replace("</ferron_write_mode>", "</ferron_write_mode><ferron_stream_commit>"
                        + interval + "</ferron_stream_commit>");
            }
            if (Boolean.getBoolean("bench.phase262"))
                xml = xml.replace("</ferron_write_mode>", "</ferron_write_mode><ferron_stream_buffer_kib>"
                        + Integer.getInteger("bench.kib", 256) + "</ferron_stream_buffer_kib>");
            if (Boolean.getBoolean("bench.phase263")) {
                String variant = System.getProperty("bench.variant");
                xml = xml.replace("</ferron_write_mode>", "</ferron_write_mode><ferron_binary_copy>"
                        + (variant.startsWith("binary") ? "Y" : "N") + "</ferron_binary_copy><ferron_double_buffer>"
                        + (variant.endsWith("double") ? "Y" : "N") + "</ferron_double_buffer>");
            }
            // Let PostgreSQL reject the malformed date, bypassing input date parsing.
            if (mode.equals("invaliddate")) xml = xml.replace("\"dataType\": \"date\"", "\"dataType\": \"string\"")
                    .replace("\"format\": \"yyyy-MM-dd\",", "");
        }
        if (!copy) xml = xml.replace("<attribute>true</attribute>", "<attribute>" + rewrite + "</attribute>")
                .replace("<commit>10000</commit>", "<commit>" + (rollbackTest ? (split ? "10000" : Boolean.getBoolean("bench.phase261") ? "800" : "10000") : mode.split("_")[1]) + "</commit>");
        if (truncate && !rollbackTest) xml = xml.replace("<commit>10000</commit>", "<commit>2</commit>");
        if (truncate && (!xml.contains("<table>" + table + "</table>") || !xml.contains("<schema>public</schema>")))
            throw new AssertionError("Expected isolated test table");
        Path file = Files.write(Paths.get(args[2], mode + "_" + run + ".ktr"), xml.getBytes(UTF_8));
        TransMeta meta = new TransMeta(file.toString());
        if (phase2311) meta.setSizeRowset(10000);
        if (meta.nrDatabases() != 1 || meta.nrSteps() != 2 ||
                !"FerronInput".equals(meta.getStep(0).getStepID()) ||
                !(plugin ? "FerronOutput" : buffered ? "UserDefinedJavaClass" : copy ? "PGBulkLoader" : "TableOutput").equals(meta.getStep(1).getStepID()))
            throw new AssertionError("Unexpected steps");
        String actual = meta.environmentSubstitute(meta.getDatabase(0).getURL());
        if (!(actual.equals(url) || actual.startsWith(url + "?")) ||
                rewrite != actual.contains("reWriteBatchedInserts=true")) throw new AssertionError("Unexpected PostgreSQL endpoint or rewrite setting");
        try (Connection db = DriverManager.getConnection(url, System.getenv("FERRON_PG_USER"), System.getenv("FERRON_PG_PASSWORD"));
                Statement stmt = db.createStatement()) {
            try (ResultSet marker = stmt.executeQuery("SHOW cluster_name")) {
                if (!marker.next() || !marker.getString(1).equals(args[3])) throw new AssertionError("Wrong cluster");
            }
            stmt.execute(read("customers.sql").replace("ferron_customers_stage", table));
            if (truncate) stmt.executeUpdate("INSERT INTO public." + table +
                    " VALUES (0,'seed','a','b','c','d','e','f','g','h','2024-01-01','i')");
            if (mode.equals("cancel")) {
                stmt.execute("CREATE OR REPLACE FUNCTION cancel_write() RETURNS trigger LANGUAGE plpgsql AS $$ "
                        + "BEGIN PERFORM pg_cancel_backend(pg_backend_pid()); PERFORM pg_sleep(0.1); RETURN NEW; END $$");
                stmt.execute("CREATE TRIGGER cancel_write BEFORE INSERT ON public." + table
                        + " FOR EACH ROW WHEN (NEW.source_index = 4001) EXECUTE FUNCTION cancel_write()");
            }
            Trans trans = new Trans(meta);
            if (phase2311) {
                trans.setVariable("FERRON_OUTPUT_PROFILE", Boolean.toString(split));
                trans.setVariable("FERRON_OUTPUT_RANGE_COPY", "false");
                trans.setVariable("FERRON_JDBC_BATCH_LIMIT", split ? Integer.toString(sendLimit) : "");
            }
            Probe probe = null;
            if ((Boolean.getBoolean("bench.phase264") || Boolean.getBoolean("bench.phase2315")) && !rollbackTest) {
                probe = new Probe(db, Paths.get(args[2], "probe-" + run + ".csv"));
                for (int i=0; i<Integer.getInteger("bench.idleSamples", 60); i++) {
                    probe.measure("idle");
                    Thread.sleep(100);
                }
            }
            boolean compare = Boolean.getBoolean("bench.phase2312") && !rollbackTest;
            if (compare && (!rewrite || !xml.contains("<use_batch>Y</use_batch>")
                    || !xml.contains("<commit>" + mode.split("_")[1] + "</commit>")))
                throw new AssertionError("Expected matching batch settings");
            long walStart = compare ? walPosition(stmt) : 0;
            long elapsed;
            try (Stress stress = Boolean.getBoolean("bench.stress") && !rollbackTest
                    ? new Stress(stmt, url, table) : null;
                 CopySampler monitor = (split || Boolean.getBoolean("bench.phase262")) && !rollbackTest
                    ? new CopySampler(db, table, probe) : null) {
                if (probe != null) probe.samples.add("start," + System.currentTimeMillis() + ",0");
                long start = System.nanoTime();
                trans.execute(null);
                trans.waitUntilFinished();
                elapsed = (System.nanoTime() - start) / 1000000;
                if (probe != null) probe.samples.add("end," + System.currentTimeMillis() + ",0");
            }
            if (probe != null) {
                Files.write(probe.path, probe.samples, UTF_8);
                Files.createFile(Paths.get(args[2], "done-" + run));
                probe.lookup.close();
            }
            if (rollbackTest) {
                if (phase26 && trans.findRunThread("Write customers").getLinesRead() != 4001)
                    throw new AssertionError("Bad record did not reach COPY");
                if (trans.getErrors() == 0 || trans.findRunThread("Write customers").getLinesRead() < 2000)
                    throw new AssertionError("Expected failure after sending data");
                try (ResultSet check = stmt.executeQuery("SELECT count(*),min(source_index) FROM public." + table)) {
                    if (!check.next() || check.getLong(1) != (truncate ? 1 : 0)
                            || (truncate && check.getLong(2) != 0)) throw new AssertionError("Partial write");
                }
                System.out.println("ROLLBACK " + mode + " stored=" + (truncate ? 1 : 0));
                return;
            }
            if (trans.getErrors() != 0 || trans.findRunThread("Write customers").getLinesRead() != expected)
                throw new AssertionError("Transformation failed");
            if (compare) {
                long wal = walPosition(stmt) - walStart;
                System.out.println("WAL_BYTES " + wal);
                Files.write(Paths.get(args[2], "wal-" + run + ".txt"), Long.toString(wal).getBytes(UTF_8));
            }
            System.out.println("LOADED " + mode + " " + elapsed);
            String hash = digest(db, table, expected);
            System.out.println("RESULT " + mode + " " + elapsed + " " + hash);
        }
    }

    public static void main(String[] args) {
        try { run(args); System.exit(0); }
        catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
