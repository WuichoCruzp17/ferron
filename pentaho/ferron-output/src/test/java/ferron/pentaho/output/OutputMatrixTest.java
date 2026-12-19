package ferron.pentaho.output;

import java.sql.*;
import java.math.BigDecimal;
import java.util.*;
import org.pentaho.di.core.KettleEnvironment;
import org.pentaho.di.core.database.*;
import org.pentaho.di.core.plugins.*;
import org.pentaho.di.core.row.RowMeta;
import org.pentaho.di.core.row.value.*;
import org.pentaho.di.trans.*;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.trans.steps.injector.InjectorMeta;
import org.pentaho.di.trans.steps.tableoutput.TableOutputMeta;

/** Only run through output_matrix.py in a disposable working directory. */
public final class OutputMatrixTest {
    private static final String[] COLUMNS = {"K","TXT","AMOUNT"};
    private static final String TEXT = "M\u00e9xico, O'Brien" + (System.getenv("MATRIX_LOCAL") == null ? "" : "\t\\N\n\r");
    private static final BigDecimal MONEY = new BigDecimal("12345.67");

    private static void write(DatabaseMeta db, String id, String table, boolean duplicate, boolean text) throws Exception {
        TransMeta meta = new TransMeta();
        meta.setName("Matrix " + id);
        meta.addDatabase(db);
        RowMeta fields = new RowMeta();
        fields.addValueMeta(new ValueMetaInteger("K"));
        fields.addValueMeta(new ValueMetaString("TXT"));
        fields.addValueMeta(text ? new ValueMetaString("AMOUNT") : new ValueMetaBigNumber("AMOUNT"));
        TableOutputMeta output = (TableOutputMeta)PluginRegistry.getInstance()
                .loadClass(StepPluginType.class, id, StepMetaInterface.class);
        output.setDefault();
        output.setDatabaseMeta(db);
        output.setTableName(table);
        output.setCommitSize(10);
        output.setUseBatchUpdate(true);
        output.setSpecifyFields(true);
        output.setFieldDatabase(COLUMNS.clone());
        output.setFieldStream(COLUMNS.clone());
        InjectorMeta injector = new InjectorMeta();
        injector.setDefault();
        StepMeta source = new StepMeta("Injector","source",injector);
        StepMeta sink = new StepMeta(id,"sink",output);
        meta.addStep(source);
        meta.addStep(sink);
        meta.addTransHop(new TransHopMeta(source,sink));
        Trans trans = new Trans(meta);
        trans.prepareExecution(null);
        RowProducer rows = trans.addRowProducer("source",0);
        trans.startThreads();
        rows.putRow(fields,new Object[]{duplicate ? 3L : 1L, TEXT, text ? MONEY.toPlainString() : MONEY});
        rows.putRow(fields,new Object[]{2L, null, null});
        rows.finished();
        trans.waitUntilFinished();
        if ((trans.getErrors() != 0) != duplicate || trans.findRunThread("sink").getLinesRead() != 2)
            throw new AssertionError("Unexpected execution outcome " + id + " duplicate=" + duplicate);
    }

    private static void verify(Statement sql, String table) throws SQLException {
        try (ResultSet r = sql.executeQuery("SELECT * FROM " + table + " ORDER BY 1")) {
            if (!r.next() || r.getLong(1)!=1 || !TEXT.equals(r.getString(2)) || MONEY.compareTo(new BigDecimal(r.getString(3)))!=0
                    || !r.next() || r.getLong(1)!=2 || r.getObject(2)!=null || r.getObject(3)!=null || r.next())
                throw new AssertionError("Unexpected stored data");
        }
    }

    private static void run(String engine) throws Exception {
        KettleEnvironment.init();
        String url, driver, user="sa", password="";
        String port = System.getenv("MATRIX_PORT");
        String marker = System.getenv("MATRIX_MARKER");
        if (marker == null || !marker.matches("m[a-f0-9]{16}")) throw new IllegalArgumentException();
        switch(engine) {
            case "h2": driver="org.h2.Driver"; url="jdbc:h2:mem:"+marker; break;
            case "hsqldb": driver="org.hsqldb.jdbc.JDBCDriver"; url="jdbc:hsqldb:mem:"+marker; break;
            case "derby": driver="org.apache.derby.jdbc.EmbeddedDriver"; url="jdbc:derby:memory:"+marker+";create=true"; break;
            case "sqlite-modern": case "sqlite-text": case "sqlite": driver="org.sqlite.JDBC"; url="jdbc:sqlite:"+marker+".db"; break;
            case "postgres": case "mysql": case "mariadb":
                if (port==null || !port.matches("[0-9]{4,5}")) throw new IllegalArgumentException();
                user=marker;
                password=System.getenv("MATRIX_PASSWORD");
                if (engine.equals("postgres")) {
                    driver="org.postgresql.Driver";
                    url="jdbc:postgresql://127.0.0.1:"+port+"/postgres";
                } else {
                    boolean maria = engine.equals("mariadb");
                    driver=maria ? "org.mariadb.jdbc.Driver" : "com.mysql.cj.jdbc.Driver";
                    url="jdbc:"+engine+"://127.0.0.1:"+port+"/"+marker;
                    String local = System.getenv("MATRIX_LOCAL");
                    if (local != null) url += (maria ? "?allowLocalInfile=" : "?allowLoadLocalInfile=")
                            + !local.equals("driver-off");
                }
                break;
            default: throw new IllegalArgumentException();
        }
        Class.forName(driver);
        DatabaseMeta db = new DatabaseMeta("Matrix","GENERIC","Native","","","",user,password);
        if (engine.equals("postgres")) db.setQuoteAllFields(true);
        boolean text = engine.equals("sqlite-text");
        db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_URL,url);
        db.getAttributes().setProperty(GenericDatabaseMeta.ATRRIBUTE_CUSTOM_DRIVER_CLASS,driver);
        try (Connection c=DriverManager.getConnection(url,user,password); Statement s=c.createStatement()) {
            if (engine.equals("postgres")) try (ResultSet r=s.executeQuery("SHOW cluster_name")) {
                if (!r.next() || !marker.equals(r.getString(1))) throw new AssertionError("Wrong cluster");
            }
            if ((engine.equals("mysql") || engine.equals("mariadb")) && !marker.equals(c.getCatalog())) throw new AssertionError("Wrong catalog");
            DatabaseMetaData md=c.getMetaData();
            System.out.println("VERSION "+md.getDatabaseProductVersion()+" / "+md.getDriverVersion());
            String q=md.getIdentifierQuoteString().trim();
            String table = (engine.equals("mysql") || engine.equals("mariadb")) || engine.equals("postgres") ? marker : marker.toUpperCase(Locale.ROOT);
            s.execute("CREATE TABLE "+table+" ("+q+"K"+q+" INTEGER PRIMARY KEY, "+q+"TXT"+q+" VARCHAR(100), "+q+"AMOUNT"+q+(text ? " VARCHAR(30))" : " DECIMAL(12,2))"));
            Database inspect=new Database(new TransMeta(), db);
            try {
                inspect.connect();
                if (!Arrays.equals(COLUMNS,inspect.getTableFieldsMeta(null,table).getFieldNames()))
                    throw new AssertionError("PDI discovery mismatch");
            } finally { inspect.disconnect(); }
            if (!Destination.columns(c,null,table).keySet().equals(new LinkedHashSet<>(Arrays.asList(COLUMNS))))
                throw new AssertionError("Ferron discovery mismatch");
            System.out.println("DISCOVERY passed");
            boolean failed = false;
            for (String id : new String[]{"TableOutput","FerronOutput"}) {
                try { write(db,id,table,false,text); }
                catch (AssertionError failure) {
                    if (!engine.equals("sqlite")) throw failure;
                    failed = true;
                    System.out.println(id+" decimal failed");
                    continue;
                }
                verify(s,table);
                System.out.println(id+" INSERT passed");
                write(db,id,table,true,text);
                verify(s,table);
                System.out.println(id+" rollback passed");
                s.executeUpdate("DELETE FROM "+table);
            }
            if ("enabled".equals(System.getenv("MATRIX_LOCAL")))
                LocalInfileTest.run(c,s,table,TEXT,MONEY);
            if (failed) throw new AssertionError("Review SQLite decimal results");
        }
    }

    public static void main(String[] args) {
        try { run(args[0]); System.exit(0); }
        catch (Throwable failure) { failure.printStackTrace(); System.exit(1); }
    }
}
