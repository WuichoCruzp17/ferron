package ferron.pentaho.output;

import java.io.*;
import java.lang.management.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.trans.steps.tableoutput.TableOutputMeta;

/** Consumes the native CSV fixture created by OutputIntegrationTest in an isolated working directory. */
public final class OutputDistributionTest {
    private static final boolean WIDE = Boolean.getBoolean("test.wideInput");
    private static final String EXTRA = ",a,b,c,d,e,f,g,h";
    private static final int SIZE = 800;
    private static final String[] MODES = {"NATIVE", "JDBC", "BATCH"};
    private static final MemoryMXBean MEMORY = ManagementFactory.getMemoryMXBean();
    private static final com.sun.management.OperatingSystemMXBean OS =
            (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();

    private static String label(int id) { return "M\u00e9xico, cliente " + id; }

    private static void csv(int rows, boolean duplicate) throws IOException {
        try (BufferedWriter file = Files.newBufferedWriter(Paths.get("customers.csv"), UTF_8)) {
            file.write("id,name,balance,active" + (WIDE ? EXTRA : "") + "\n");
            for (int i=1; i<=rows; i++) {
                int id = duplicate && i == rows ? 1 : i;
                file.write(id + ",\"" + label(id) + "\",2,true" + (WIDE ? EXTRA : "") + "\n");
            }
        }
    }

    private static String verify(Statement s, int expected) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (ResultSet r = s.executeQuery("SELECT * FROM ITEMS ORDER BY ID")) {
            for (int i=1; i<=expected; i++) {
                if (!r.next() || r.getInt(1)!=i || !label(i).equals(r.getString(2)))
                    throw new AssertionError("Unexpected destination at row " + i);
                if (WIDE) {
                    String[] values = {"2","true","a","b","c","d","e","f","g","h"};
                    for (int k=0;k<values.length;k++)
                        if (!values[k].equals(r.getString(k+3))) throw new AssertionError("Wrong wide field " + k);
                }
                digest.update((i + "\t" + r.getString(2) + "\n").getBytes(UTF_8));
            }
            if (r.next()) throw new AssertionError("Extra destination row");
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format("%02x", b & 255));
        return hex.toString();
    }

    // Pan runs each step on its own worker thread. Read the counter before that thread exits.
    private static final class Allocations implements org.pentaho.di.trans.step.StepListener {
        private final com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        volatile long bytes = -1;
        volatile double cpuMs = -1;
        Allocations() {
            if (threads.isCurrentThreadCpuTimeSupported() && !threads.isThreadCpuTimeEnabled())
                threads.setThreadCpuTimeEnabled(true);
            if (threads.isThreadAllocatedMemorySupported() && !threads.isThreadAllocatedMemoryEnabled())
                threads.setThreadAllocatedMemoryEnabled(true);
        }

        public void stepActive(Trans trans, StepMeta meta, StepInterface step) { }

        public void stepFinished(Trans trans, StepMeta meta, StepInterface step) {
            if (threads.isThreadAllocatedMemorySupported())
                bytes = threads.getThreadAllocatedBytes(Thread.currentThread().getId());
            if (threads.isCurrentThreadCpuTimeSupported()) {
                long nanos = threads.getCurrentThreadCpuTime();
                if (nanos >= 0) cpuMs = nanos / 1e6;
            }
        }
    }

    private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans();

    private static long gc(boolean time) {
        long total = 0;
        for (GarbageCollectorMXBean bean : COLLECTORS) {
            long value = time ? bean.getCollectionTime() : bean.getCollectionCount();
            if (value < 0) return -1;
            total += value;
        }
        return total;
    }

    private static void measure(Statement s, String xml, String mode, int trial, int rows,
                                boolean duplicate, PrintWriter report) throws Exception {
        measure(s, xml, mode, trial, rows, duplicate, report, Integer.getInteger("test.rowsetSize", 0), SIZE);
    }

    private static void measure(Statement s, String xml, String mode, int trial, int rows,
                                boolean duplicate, PrintWriter report, int rowsetSize, int batch) throws Exception {
        s.execute("TRUNCATE TABLE ITEMS");
        String config = mode.equals("NATIVE") ? xml.replace("<type>FerronOutput</type>", "<type>TableOutput</type>")
                : xml.replace("<ferron_write_mode>AUTO", "<ferron_write_mode>" + mode);
        Path file = Paths.get("trial.ktr").toAbsolutePath();
        Files.write(file, config.getBytes(UTF_8));
        TransMeta meta = new TransMeta(file.toString());
        if (rowsetSize > 0) meta.setSizeRowset(rowsetSize);
        TableOutputMeta step = (TableOutputMeta)meta.findStep("Valid rows").getStepMetaInterface();
        if (mode.equals("NATIVE") ? step.getClass()!=TableOutputMeta.class :
                !step.getXML().contains("<ferron_write_mode>"+mode+"</ferron_write_mode>"))
            throw new AssertionError("Wrong step or mode");
        if (Boolean.getBoolean("test.orderedInput")) {
            step.setFieldStream(WIDE ? ("id,name,balance,active" + EXTRA).split(",") : new String[]{"id", "name"});
            step.setFieldDatabase(WIDE ? ("ID,LABEL,V1,V2,V3,V4,V5,V6,V7,V8,V9,V10").split(",") : new String[]{"ID", "LABEL"});
        }
        step.setCommitSize(batch);
        step.setUseBatchUpdate(true);
        Trans t = new Trans(meta);
        if (Boolean.getBoolean("test.batchMatrix")) {
            t.setVariable("FERRON_OUTPUT_PROFILE", "false");
            t.setVariable("FERRON_JDBC_BATCH_LIMIT", "");
            t.setVariable("FERRON_OUTPUT_RANGE_COPY", "false");
        }
        if (Boolean.getBoolean("test.batchProfile"))
            t.setVariable("FERRON_JDBC_BATCH_LIMIT", System.getProperty("test.jdbcBatchLimit", ""));
        if (Boolean.getBoolean("test.orderedInput"))
            t.setVariable("FERRON_OUTPUT_RANGE_COPY", "true");
        if (Boolean.getBoolean("test.batchProfile"))
            t.setVariable("FERRON_OUTPUT_PROFILE", Boolean.toString(trial % 4 == 1 || trial % 4 == 0));
        AtomicLong peak = new AtomicLong();
        ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
        sampler.scheduleAtFixedRate(() -> peak.accumulateAndGet(MEMORY.getHeapMemoryUsage().getUsed(), Math::max),
                0, 10, TimeUnit.MILLISECONDS);
        Allocations allocations = new Allocations();
        long collections = gc(false), gcMillis = gc(true);
        long cpu = OS.getProcessCpuTime(), start = System.nanoTime();
        long elapsed;
        try {
            t.prepareExecution(null);
            ((BaseStep)t.findRunThread("Valid rows")).addStepListener(allocations);
            t.startThreads();
            t.waitUntilFinished();
            elapsed = System.nanoTime()-start;
            cpu = OS.getProcessCpuTime()-cpu;
        } finally { sampler.shutdownNow(); }
        if ((t.getErrors()!=0)!=duplicate) throw new AssertionError("Unexpected transformation status");
        collections = collections < 0 ? -1 : gc(false) - collections;
        gcMillis = gcMillis < 0 ? -1 : gc(true) - gcMillis;
        int expected = duplicate ? batch : rows;
        String hash = verify(s,expected);
        if (trial > 0 && Boolean.getBoolean("test.batchMatrix")) report.print(rowsetSize + "," + batch + ",");
        if (trial>0) report.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%d,%.3f,%.3f,%.3f,%.1f,%s,%d,%d,%d,%.3f%n",
                mode,trial,rows,expected,rows-expected,t.getErrors(),elapsed/1e6,cpu/1e6,
                peak.get()/1048576.0,expected*1e9/elapsed,hash,allocations.bytes,collections,gcMillis,allocations.cpuMs);
    }

    private static void matrix(Statement s, String xml, PrintWriter out) throws Exception {
        List<int[]> cases = new ArrayList<>();
        for (int queue : new int[]{1000, 5000, 10000, 20000})
            for (int batch : new int[]{200, 800, 2000}) {
                cases.add(new int[]{queue, batch});
                measure(s, xml, "BATCH", 0, 100000, false, out, queue, batch);
            }
        csv(400003, false);
        Random random = new Random(2310);
        for (int round = 1; round <= 6; round++) {
            if (round % 2 == 1) Collections.shuffle(cases, random);
            else Collections.reverse(cases);
            for (int[] c : cases) measure(s, xml, "BATCH", round, 400003, false, out, c[0], c[1]);
            System.out.println("Matrix round " + round + " passed");
        }
        for (int[] c : cases) {
            csv(c[1] + 3, true);
            measure(s, xml, "BATCH", 7, c[1] + 3, true, out, c[0], c[1]);
        }
        if (out.checkError()) throw new IOException("Cannot write matrix");
    }

    private static void test() throws Exception {
        KettleEnvironment.init();
        if (org.pentaho.di.core.plugins.PluginRegistry.getInstance().findPluginWithId(
                org.pentaho.di.core.plugins.StepPluginType.class, "FerronInput") != null)
            throw new AssertionError("Ferron Input must not be loaded during isolated tests");
        String xml = new String(Files.readAllBytes(Paths.get("roundtrip.ktr")), UTF_8);
        if (!xml.contains("jdbc:h2:mem:output") || !xml.contains("<type>CsvInput</type>"))
            throw new AssertionError("Expected local native CSV fixture");
        if (Boolean.getBoolean("test.orderedInput")) {
            String normal = xml.replace("<lazy_conversion>Y</lazy_conversion>", "<lazy_conversion>N</lazy_conversion>");
            if (normal.equals(xml)) throw new AssertionError("Missing lazy conversion setting");
            if (WIDE) {
                int end = normal.indexOf("</fields>", normal.indexOf("<type>CsvInput</type>"));
                StringBuilder extra = new StringBuilder();
                for (String field : EXTRA.substring(1).split(","))
                    extra.append("<field><name>").append(field).append("</name><type>String</type></field>");
                normal = normal.substring(0,end) + extra + normal.substring(end);
            }
            xml = normal;
        }
        try (Connection c=DriverManager.getConnection("jdbc:h2:mem:output","sa","");
             Statement s=c.createStatement();
             PrintWriter out=new PrintWriter(Files.newBufferedWriter(Paths.get("distribution.csv"),UTF_8))) {
            s.execute("CREATE TABLE ITEMS(ID INTEGER PRIMARY KEY, LABEL VARCHAR(100)" + (WIDE ? ",V1 VARCHAR,V2 VARCHAR,V3 VARCHAR,V4 VARCHAR,V5 VARCHAR,V6 VARCHAR,V7 VARCHAR,V8 VARCHAR,V9 VARCHAR,V10 VARCHAR" : "") + ")");
            if (Boolean.getBoolean("test.batchMatrix")) out.print("rowset_size,batch_size,");
            out.println("mode,trial,input_rows,verified_rows,uncommitted_rows,errors,wall_ms,cpu_ms,peak_heap_mib,verified_rows_s,sha256,output_thread_bytes,gc_count,gc_ms,output_thread_cpu_ms");
            csv(100000,false);
            if (Boolean.getBoolean("test.batchMatrix")) {
                matrix(s, xml, out);
                return;
            }
            if (Boolean.getBoolean("test.batchProfile")) {
                for (int i=-2; i<=0; i++) measure(s,xml,"BATCH",i,100000,false,out);
                csv(400003,false);
                for (int i=1; i<=12; i++) measure(s,xml,"BATCH",i,400003,false,out);
                csv(SIZE+3,true);
                measure(s,xml,"BATCH",13,SIZE+3,true,out);
                if (out.checkError()) throw new IOException("Cannot write profile");
                return;
            }
            for (int round=0; round<2; round++)
                for (String mode : MODES) measure(s,xml,mode,0,100000,false,out);
            csv(400003,false);
            for (int trial=1; trial<=6; trial++)
                for (int i=0; i<MODES.length; i++)
                    measure(s,xml,MODES[(i+trial-1)%MODES.length],trial,400003,false,out);
            csv(SIZE+3,true);
            for (String mode : new String[]{"JDBC","BATCH"})
                measure(s,xml,mode,7,SIZE+3,true,out);
            if (out.checkError()) throw new IOException("Cannot write report");
        }
    }

    public static void main(String[] args) {
        try { test(); }
        catch (Throwable e) { e.printStackTrace(); System.exit(1); }
        System.out.println("Distribution and rollback checks passed");
        System.exit(0);
    }
}
