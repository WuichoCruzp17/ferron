import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.row.RowMetaInterface;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.RowAdapter;
import static java.nio.charset.StandardCharsets.UTF_8;

public class TransportBench {
    // Optional diagnostics. Count bytes allocated by the producer between
    // its first and last emitted rows, excluding startup and downstream work.
    static final class Memory extends RowAdapter {
        final com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
        long remaining, producer, first, allocated = -1, collections, gcMillis;

        Memory(long rows) {
            remaining = rows;
            if (!threads.isThreadAllocatedMemorySupported()) throw new IllegalStateException("Allocation counters unavailable");
            if (!threads.isThreadAllocatedMemoryEnabled()) threads.setThreadAllocatedMemoryEnabled(true);
            for (GarbageCollectorMXBean bean : collectors) {
                collections -= bean.getCollectionCount();
                gcMillis -= bean.getCollectionTime();
            }
        }

        public void rowWrittenEvent(RowMetaInterface fields, Object[] row) {
            if (producer == 0) {
                producer = Thread.currentThread().getId();
                first = threads.getThreadAllocatedBytes(producer);
            }
            if (--remaining == 0) {
                if (Thread.currentThread().getId() != producer || first < 0) throw new AssertionError("Invalid producer");
                allocated = threads.getThreadAllocatedBytes(producer) - first;
            }
        }

        void report() {
            if (remaining != 0 || allocated < 0) throw new AssertionError("Allocation sample missing");
            for (GarbageCollectorMXBean bean : collectors) {
                collections += bean.getCollectionCount();
                gcMillis += bean.getCollectionTime();
            }
            System.out.println("MEMORY " + allocated + " " + collections + " " + gcMillis);
        }
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // Build only the customer input step. Never load the database transformation.
    private static String nativeInput(String csv) {
        String[] fields = {"Index", "Customer Id", "First Name", "Last Name", "Company", "City",
                "Country", "Phone 1", "Phone 2", "Email", "Subscription Date", "Website"};
        StringBuilder xml = new StringBuilder("<type>CsvInput</type><copies>1</copies><filename>")
                .append(escape(csv)).append("</filename><separator>,</separator><enclosure>\"</enclosure>")
                .append("<header>Y</header><buffer_size>50000</buffer_size><lazy_conversion>N</lazy_conversion>")
                .append("<parallel>N</parallel><newline_possible>Y</newline_possible><format>mixed</format>")
                .append("<encoding>UTF-8</encoding><fields>");
        for (int i = 0; i < fields.length; i++) {
            xml.append("<field><name>").append(fields[i]).append("</name><type>")
                    .append(i == 0 ? "Integer" : i == 10 ? "Date" : "String").append("</type>")
                    .append(i == 10 ? "<format>yyyy-MM-dd</format>" : "")
                    .append("<length>-1</length><precision>-1</precision><trim_type>none</trim_type></field>");
        }
        return xml.append("</fields>").toString();
    }

    static void run(String[] args) throws Exception {
        Path dir = Paths.get(args[0]);
        String template = new String(Files.readAllBytes(Paths.get("pentaho/example/FerronDemo.ktr")), UTF_8);
        String config = new String(Files.readAllBytes(Paths.get(args[2])), UTF_8);
        String xml = template.substring(0, template.indexOf("<csv_path>") + 10)
                + escape(Paths.get(args[1]).toAbsolutePath().toString())
                + "</csv_path><config_json>" + escape(config)
                + template.substring(template.indexOf("</config_json>"));
        String mode = System.getProperty("bench.transport");
        boolean nativeCsv = "csv".equals(mode);
        if (nativeCsv) {
            xml = xml.substring(0, xml.indexOf("<type>FerronInput</type>"))
                    + nativeInput(Paths.get(args[1]).toAbsolutePath().toString())
                    + xml.substring(xml.indexOf("</step>"));
        } else if ("ftb1".equals(mode)) {
            xml = xml.replace("<csv_path>", "<binary>Y</binary><csv_path>");
        }
        Path file = Files.write(dir.resolve("input.ktr"), xml.getBytes(UTF_8));
        KettleEnvironment.init();
        TransMeta meta = new TransMeta(file.toString());
        if (meta.nrDatabases() != 0 || meta.nrSteps() != 2
                || !(nativeCsv ? "CsvInput" : "FerronInput").equals(meta.getStep(0).getStepID())
                || !"Dummy".equals(meta.getStep(1).getStepID())) throw new AssertionError("Unsafe flow");
        Trans trans = new Trans(meta);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                new DigestOutputStream(new OutputStream() {
                    public void write(int b) {}
                    public void write(byte[] b, int off, int len) {}
                }, digest)));
        boolean verify = args[4].equals("verify");
        Memory memory = Boolean.getBoolean("bench.memory") && !verify ? new Memory(Long.parseLong(args[3])) : null;
        long start = System.nanoTime();
        trans.prepareExecution(null);
        if (memory != null) trans.findRunThread(meta.getStep(0).getName()).addRowListener(memory);
        if (verify) trans.findRunThread("Valid rows").addRowListener(new RowAdapter() {
            public void rowReadEvent(RowMetaInterface fields, Object[] row) {
                try {
                    // The customer fixture has twelve non-null typed fields.
                    for (int i = 0; i < 12; i++) {
                        if (i == 0) out.writeLong((Long) row[i]);
                        else if (i == 10) out.writeLong(((Date) row[i]).getTime());
                        else out.writeUTF((String) row[i]);
                    }
                } catch (IOException e) { throw new UncheckedIOException(e); }
            }
        });
        trans.startThreads();
        trans.waitUntilFinished();
        long millis = (System.nanoTime() - start) / 1000000;
        if (memory != null) memory.report();
        out.close();
        long rows = trans.findRunThread("Valid rows").getLinesRead();
        if (trans.getErrors() != 0 || rows != Long.parseLong(args[3])) throw new AssertionError("Rows " + rows);
        String result = verify ? Base64.getEncoder().encodeToString(digest.digest()) : Long.toString(millis);
        System.out.println("RESULT " + System.getProperty("bench.transport") + " " + args[4] + " " + result);
    }

    public static void main(String[] args) {
        try { run(args); System.exit(0); }
        catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
