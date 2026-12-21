package ferron.pentaho.output;

import java.nio.file.*;
import java.sql.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.row.RowMetaInterface;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.trans.steps.dummytrans.DummyTransMeta;

/** Runs only inside the disposable loopback cluster created by postgres.ps1. */
public final class PostgresLengthTest {
    private static final String WRITE = "Write customers";
    private static final String TABLE = "length_items";
    private static final String EXACT = "\u00e9\u6771\uD83D\uDE00"; // three code points, four UTF-16 units
    private static final String OVER = EXACT + "X";
    private static final String HEADER = "Index,Customer Id,First Name,Last Name,Company,City,Country,"
            + "Phone 1,Phone 2,Email,Subscription Date,Website\n";

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void route(TransMeta meta) {
        StepMeta writer = meta.findStep(WRITE);
        StepMeta sink = new StepMeta("Dummy", "Errors", new DummyTransMeta());
        meta.addStep(sink);
        meta.addTransHop(new TransHopMeta(writer, sink));
        StepErrorMeta errors = new StepErrorMeta(meta, writer, sink);
        errors.setEnabled(true);
        errors.setErrorCodesValuename("code");
        errors.setErrorFieldsValuename("column");
        errors.setNrErrorsValuename("count");
        writer.setStepErrorMeta(errors);
    }

    private static void trial(Statement stmt, Path dir, String url, String template,
                              String variant, String scenario, boolean routed) throws Exception {
        String mode = variant.startsWith("COPY") ? "BULK" : variant;
        boolean binary = variant.contains("binary");
        String options = "<type>FerronOutput</type><ferron_write_mode>" + mode + "</ferron_write_mode>"
                + "<ferron_length_validation><enabled>Y</enabled><target>last_name</target>"
                + "<target>first_name</target></ferron_length_validation>";
        if (variant.startsWith("COPY")) {
            options += "<ferron_stream_commit>" + (variant.contains("window") ? 2 : 0) + "</ferron_stream_commit>"
                    + "<ferron_binary_copy>" + (binary ? "Y" : "N") + "</ferron_binary_copy>"
                    + "<ferron_double_buffer>" + (variant.contains("double") ? "Y" : "N") + "</ferron_double_buffer>";
        }
        String xml = template.replace("<type>TableOutput</type>", options)
                .replace("ferron_customers_stage", TABLE).replace("<commit>10000</commit>", "<commit>2</commit>")
                .replace("<truncate>N</truncate>", "<truncate>Y</truncate>");
        check(xml.contains("<table>" + TABLE + "</table>") && xml.contains("<schema>public</schema>"), "Target");
        List<Integer> accepted = new ArrayList<>(), invalid = new ArrayList<>();
        StringBuilder csv = new StringBuilder(HEADER);
        for (int i = 1; i <= 8; i++) {
            boolean bad = scenario.equals("all") || (scenario.equals("mixed") && (i == 1 || i == 4 || i == 8));
            (bad ? invalid : accepted).add(i);
            csv.append(i).append(",C").append(i).append(',').append(bad && i != 4 ? OVER : EXACT)
               .append(',').append(bad ? OVER : "Lee")
               .append(",Acme,City,MX,111,222,a@example.org,2024-02-29,example.org\n");
        }
        Files.write(dir.resolve("length.csv"), csv.toString().getBytes(UTF_8));
        TransMeta meta = new TransMeta(Files.write(dir.resolve("length.ktr"), xml.getBytes(UTF_8)).toString());
        String actual = meta.environmentSubstitute(meta.getDatabase(0).getURL());
        check(meta.nrDatabases()==1 && meta.nrSteps()==2 && (actual.equals(url) || actual.startsWith(url+"?")), "Endpoint");
        if (routed) route(meta);
        stmt.execute("TRUNCATE public.length_items");
        stmt.execute("INSERT INTO public.length_items VALUES (0,'seed','old','row','a','b','c','d','e','f','2024-01-01','g')");
        Trans run = new Trans(meta);
        run.prepareExecution(null);
        List<String> errors = new ArrayList<>();
        if (routed) run.findRunThread("Errors").addRowListener(new RowAdapter() {
            @Override public void rowReadEvent(RowMetaInterface fields, Object[] row) {
                errors.add(row[fields.indexOfValue("Index")] + "/" + row[fields.indexOfValue("column")]
                        + "/" + row[fields.indexOfValue("code")] + "/" + row[fields.indexOfValue("count")]);
            }
        });
        run.startThreads();
        run.waitUntilFinished();
        StepInterface writer = run.findRunThread(WRITE);
        check(run.getErrors()==0 && writer.getLinesRead()==8 && writer.getLinesRejected()==invalid.size()
                && writer.getLinesOutput()==accepted.size(), "Incorrect PDI counters");
        List<String> expected = new ArrayList<>();
        if (routed) for (int i : invalid)
            expected.add(i + "/" + (i==4 ? "last_name" : "first_name") + "/FERRON_LENGTH_EXCEEDED/1");
        check(expected.equals(errors), "Error hop mismatch " + errors);
        List<Integer> stored = new ArrayList<>();
        try (ResultSet rs = stmt.executeQuery("SELECT source_index,customer_id,first_name,last_name FROM public.length_items ORDER BY 1")) {
            while (rs.next()) {
                int id = rs.getInt(1);
                stored.add(id);
                check(id==0 ? "seed".equals(rs.getString(2)) : ("C"+id).equals(rs.getString(2))
                        && EXACT.equals(rs.getString(3)) && "Lee".equals(rs.getString(4)), "Changed row");
            }
        }
        check(stored.equals(accepted.isEmpty() ? Collections.singletonList(0) : accepted), "Stored rows " + stored);
        System.out.println("LENGTH_OK " + variant + "," + scenario + "," + routed + ",8,"
                + accepted.size() + "," + invalid.size() + "," + errors.size() + "," + stored.contains(0));
    }

    private static void run(Path dir, String marker) throws Exception {
        String port = System.getenv("FERRON_PG_PORT");
        check(port.matches("[0-9]{5}") && marker.matches("ferron_[a-f0-9]{32}"), "Local only");
        String url = "jdbc:postgresql://127.0.0.1:" + port + "/postgres";
        for (String key : new String[]{"HOST","PORT","DATABASE","USER","PASSWORD"})
            System.setProperty("FERRON_PG_" + key, System.getenv("FERRON_PG_" + key));
        System.setProperty("FERRON_CUSTOMERS_CSV", dir.resolve("length.csv").toString());
        KettleEnvironment.init();
        String template = new String(Files.readAllBytes(Paths.get("pentaho/ferron-output/src/test/resources/CustomersBatch.ktr")), UTF_8);
        String ddl = new String(Files.readAllBytes(Paths.get("pentaho/example/postgres/customers.sql")), UTF_8)
                .replace("ferron_customers_stage", TABLE).replace("first_name text", "first_name varchar(3)")
                .replace("last_name text", "last_name varchar(3)");
        try (Connection db = DriverManager.getConnection(url, System.getenv("FERRON_PG_USER"), System.getenv("FERRON_PG_PASSWORD"));
             Statement stmt = db.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SHOW cluster_name")) {
                check(rs.next() && marker.equals(rs.getString(1)), "Unexpected cluster");
            }
            if (Boolean.getBoolean("bench.lengthPerformance")) {
                PostgresLengthBenchmark.run(stmt, dir, url, template, ddl);
                return;
            }
            stmt.execute(ddl);
            for (String variant : new String[]{"JDBC","BATCH","BULK","COPY","COPY_window","COPY_binary","COPY_binary_double"})
                for (String scenario : new String[]{"clean","mixed","all"})
                    for (boolean routed : new boolean[]{false,true})
                        trial(stmt, dir, url, template, variant, scenario, routed);
        }
    }

    public static void main(String[] args) {
        try { run(Paths.get(args[0]), args[1]); System.exit(0); }
        catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
    }
}
