package ferron.pentaho.output;

import ferron.database.core.*;
import ferron.database.jdbc.WriteSelection.Mode;
import java.io.PrintWriter;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.logging.Logger;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.database.*;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.core.row.value.*;
import org.pentaho.di.trans.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Test-only local driver. Count structure reads on the actual PDI session. */
public final class CacheBenchmark implements Driver {
    private static final String URL = "jdbc:h2:mem:cachebench";
    private static final String TEST_URL = "jdbc:ferronbench:local";
    private static final String[] NAMES = {"ID","LABEL","AMOUNT","FLAG"};
    private static final String[] POLICIES = {"OFF","CACHE","VALIDATE"};
    private static final int BATCH = 800;
    private static int queries;

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target,args); }
        catch (InvocationTargetException e) { throw e.getCause(); }
    }

    public Connection connect(String url, Properties props) throws SQLException {
        if (!acceptsURL(url)) return null;
        Connection db = DriverManager.getConnection(URL,"sa","");
        ClassLoader loader = getClass().getClassLoader();
        return (Connection)Proxy.newProxyInstance(loader,new Class[]{Connection.class},(p,m,a)->{
            Object result = invoke(db,m,a);
            if (!m.getName().equals("createStatement")) return result;
            return Proxy.newProxyInstance(loader,new Class[]{Statement.class},(proxy,method,args)->{
                if (method.getName().equals("executeQuery") && args[0].toString().contains("WHERE 1=0"))
                    queries++;
                return invoke(result,method,args);
            });
        });
    }

    public boolean acceptsURL(String url) { return TEST_URL.equals(url); }
    public int getMajorVersion() { return 1; }
    public int getMinorVersion() { return 0; }
    public boolean jdbcCompliant() { return false; }
    public Logger getParentLogger() { return Logger.getGlobal(); }
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties p) { return new DriverPropertyInfo[0]; }

    private static void verify(Statement sql, List<Object[]> rows) throws SQLException {
        try (ResultSet r = sql.executeQuery("SELECT ID,LABEL,AMOUNT,FLAG FROM ITEMS ORDER BY ID")) {
            for (Object[] row : rows) {
                if (!r.next() || r.getLong(1)!=(Long)row[0] || !Objects.equals(row[1],r.getString(2))
                        || !row[2].equals(r.getBigDecimal(3)) || !row[3].equals(r.getObject(4)))
                    throw new AssertionError("Unexpected row " + row[0]);
            }
            if (r.next()) throw new AssertionError("Extra row");
        }
    }

    private static void test() throws Exception {
        KettleEnvironment.init();
        DriverManager.registerDriver(new CacheBenchmark());
        DatabaseMeta db = new DatabaseMeta("Bench","GENERIC","Native","","","","sa","");
        db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_URL, TEST_URL);
        db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_DRIVER_CLASS, CacheBenchmark.class.getName());
        TransMeta meta = new TransMeta();
        meta.setName("Cache benchmark");
        meta.addDatabase(db);
        Trans trans = new Trans(meta);
        FerronOutputMeta step = new FerronOutputMeta();
        step.setDefault();
        step.setDatabaseMeta(db);
        step.setFieldDatabase(NAMES);
        step.setFieldStream(NAMES);
        ValueMetaInterface[] fields = {new ValueMetaInteger("ID"),new ValueMetaString("LABEL"),
            new ValueMetaBigNumber("AMOUNT"),new ValueMetaBoolean("FLAG")};
        List<WritePlan.Column> columns = new ArrayList<>();
        for (int i=0;i<NAMES.length;i++) columns.add(new WritePlan.Column(i,NAMES[i]));
        List<Object[]> data = new ArrayList<>();
        for (long i=1;i<=100003;i++)
            data.add(new Object[]{i,i%7==0?null:"M\u00e9xico "+i,BigDecimal.valueOf(i,2),i%2==0});
        try (Connection observer = DriverManager.getConnection(URL,"sa","");
             Statement sql = observer.createStatement();
             PrintWriter report = new PrintWriter(Files.newBufferedWriter(Paths.get("cache.csv"),UTF_8))) {
            sql.execute("CREATE TABLE ITEMS(ID BIGINT PRIMARY KEY,LABEL VARCHAR(80),AMOUNT DECIMAL(20,2),FLAG BOOLEAN)");
            TableMetadataCache.Lookup lookup = new TableMetadataCache.Lookup("Bench","PUBLIC","ITEMS",NAMES,NAMES,fields);
            TableMetadataCache[] caches = {TableMetadataCache.OFF,
                TableMetadataCache.repository(lookup.capture(observer,false).xml()),
                TableMetadataCache.repository(lookup.capture(observer,true).xml())};
            if (!caches[1].reusable() || !caches[2].validate) throw new AssertionError("Snapshot not restored");
            report.println("mode,rows,trial,position,policy,queries,setup_ns,write_ns,close_ns,total_ns");
            for (int size : new int[]{10,100003}) {
                List<Object[]> rows = data.subList(0,size);
                int rounds = size==10 ? 30 : 9;
                for (int trial = size==10 ? -8 : -2; trial<=rounds; trial++) {
                    for (int k=0;k<2;k++) {
                        Mode mode = (k+trial)%2==0 ? Mode.JDBC : Mode.BATCH;
                        for (int position=0; position<3; position++) {
                            int index = Math.floorMod(trial+position,3);
                            step.cache = caches[index];
                            sql.execute("TRUNCATE TABLE ITEMS");
                            queries = 0;
                            long ready, written, start = System.nanoTime();
                            try (PdiWriteSession session = PdiWriteSession.openMapped(trans,trans,null,step,BATCH,
                                    "PUBLIC","ITEMS",fields)) {
                                WritePlan plan = new WritePlan("PUBLIC","ITEMS",columns,session.transaction());
                                session.select(plan,mode,false,false);
                                session.configureParameters(fields);
                                WriteExecutor executor = new WriteExecutor(session);
                                ready = System.nanoTime();
                                for (int offset=0;offset<size;offset+=BATCH) {
                                    int end = Math.min(offset+BATCH,size);
                                    if (executor.executeMapped(plan,rows.subList(offset,end),()->false).committed!=end-offset)
                                        throw new AssertionError("Commit count mismatch");
                                }
                                written = System.nanoTime();
                            }
                            long finish = System.nanoTime();
                            if (queries!=(index==1?0:1)) throw new AssertionError(POLICIES[index]+" queries="+queries);
                            verify(sql,rows);
                            if (trial>0) report.println(mode+","+size+","+trial+","+position+","+POLICIES[index]+","+
                                    queries+","+(ready-start)+","+(written-ready)+","+(finish-written)+","+(finish-start));
                        }
                    }
                }
                System.out.println("Verified JDBC/BATCH cache policies rows="+size+" rounds="+rounds);
            }
            if (report.checkError()) throw new java.io.IOException("Cannot save benchmark");
        }
    }

    public static void main(String[] args) {
        try { test(); }
        catch (Throwable error) { error.printStackTrace(); System.exit(1); }
        System.exit(0);
    }
}
