import java.nio.file.*;
import java.sql.*;
import java.util.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.trans.Trans;
import org.pentaho.di.trans.TransMeta;
import org.pentaho.di.trans.steps.tableoutput.TableOutputMeta;
import static java.nio.charset.StandardCharsets.UTF_8;

// Run from the repository root. Only the generated public table receives writes.
public class Phase20Bench {
    static TransMeta prepare(Path dir, String file, String table) throws Exception {
        String xml = new String(Files.readAllBytes(Paths.get("docs/benchmark", file)), UTF_8)
                .replace("${Internal.Transformation.Filename.Directory}/../customers.csv",
                         Paths.get("docs/customers.csv").toRealPath().toString().replace("&", "&amp;"))
                .replace("<table>ferron_bench_customers</table>", "<table>" + table + "</table>")
                .replace("<truncate>Y</truncate>", "<truncate>N</truncate>");
        Path copy = Files.write(dir.resolve(file), xml.getBytes(UTF_8));
        TransMeta meta = new TransMeta(copy.toString());
        if (meta.nrSteps()!=3 || meta.nrDatabases()!=1 || meta.findStep("Table output")==null)
            throw new IllegalStateException("Unexpected transformation");
        Set<String> ids = new HashSet<>(Arrays.asList("Dummy","TableOutput",
                file.startsWith("01") ? "FerronInput" : "CsvInput"));
        for(int i=0;i<3;i++) if(!ids.remove(meta.getStep(i).getStepID()))
            throw new IllegalStateException("Unexpected step");
        TableOutputMeta out = (TableOutputMeta)meta.findStep("Table output").getStepMetaInterface();
        if (!table.equals(out.getTableName()) || out.truncateTable() || out.isTableNameInField())
            throw new IllegalStateException("Invalid destination");
        out.setSchemaName("public");
        return meta;
    }

    static void run(Path dir) throws Exception {
        KettleEnvironment.init();
        String name = "ferron_p20_" + UUID.randomUUID().toString().replace("-", "");
        String table = "public." + name;
        TransMeta[] plans = {prepare(dir,"01-Ferron.ktr",name),prepare(dir,"02-Native.ktr",name)};
        String url = plans[0].environmentSubstitute(plans[0].getDatabase(0).getURL());
        if (!url.matches("jdbc:postgresql://(localhost|127[.]0[.]0[.]1):[0-9]+/.*")
                || !url.equals(plans[1].environmentSubstitute(plans[1].getDatabase(0).getURL())))
            throw new IllegalStateException("Expected same local connection");
        String user = plans[0].getVariable("FERRON_PG_USER");
        String pass = plans[0].getVariable("FERRON_PG_PASSWORD");
        try(Connection db = DriverManager.getConnection(url,user,pass);
            Statement sql = db.createStatement()) {
            sql.execute("SET lock_timeout='5s'");
            sql.execute("CREATE TABLE " + table + " (LIKE public.ferron_bench_customers INCLUDING INDEXES)");
            try {
                System.out.println("CREATED " + table);
                String reference = null;
                for(int round=0;round<=3;round++) for(int pos=0;pos<2;pos++) {
                    int i = (round+pos+1)%2;
                    if (round+pos>0) sql.execute("TRUNCATE TABLE " + table);
                    Trans trans = new Trans(plans[i]);
                    long start = System.nanoTime();
                    trans.execute(null);
                    trans.waitUntilFinished();
                    long ms = (System.nanoTime()-start)/1000000;
                    if(trans.getErrors()!=0 || trans.findRunThread("Table output").getLinesOutput()!=2000000)
                        throw new IllegalStateException("Unexpected PDI output");
                    try(ResultSet r = sql.executeQuery("SELECT count(*),sum(hashtextextended(row_to_json(t)::text,0)) FROM "+table+" t")) {
                        if(!r.next() || r.getLong(1)!=2000000 || (reference!=null && !reference.equals(r.getString(2))))
                            throw new IllegalStateException("Output differs");
                        reference=r.getString(2);
                    }
                    System.out.println("RESULT "+round+","+(pos+1)+","+(i==0?"ftb1":"csv")+","+ms+",2000000,"+reference);
                }
            } finally {
                sql.execute("DROP TABLE " + table);
                System.out.println("REMOVED " + table);
            }
        }
    }
    public static void main(String[] args) {
        try {run(Paths.get(args[0]));System.exit(0);}
        catch(Throwable t){t.printStackTrace();System.exit(1);}
    }
}
