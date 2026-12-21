package ferron.pentaho.output;

import java.lang.reflect.*;
import java.sql.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.core.row.value.*;
import org.pentaho.di.core.xml.XMLHandler;

public final class TableMetadataCacheTest {
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }

    private static TableMetadataCache.Lookup lookup(String reference, String table, String source, ValueMetaInterface field) {
        return new TableMetadataCache.Lookup(reference, "PUBLIC", table, new String[]{source},
                new String[]{"TXT"}, new ValueMetaInterface[]{field});
    }

    private static void changed(TableMetadataCache.Lookup lookup, Connection c, TableMetadataCache cache,
                                boolean truncate) throws Exception {
        try {
            lookup.resolve(c,cache,truncate);
            throw new AssertionError("Stale metadata accepted");
        } catch (TableMetadataCache.Changed expected) { }
    }

    private static void lengths(Connection db, Statement s) throws Exception {
        s.execute("CREATE TABLE WIDTHS (A VARCHAR(35), B CHAR(7), C DECIMAL(12,2), D DATE, E CLOB, F VARBINARY(9))");
        java.util.Map<String, DestinationColumn> columns = Destination.columns(db, "PUBLIC", "WIDTHS");
        check(String.join(",", columns.keySet()).equals("A,B,C,D,E,F"));
        check(columns.get("A").type == Types.VARCHAR && columns.get("A").textLength().getAsInt() == 35);
        check(columns.get("B").textLength().getAsInt() == 7);
        for (String name : new String[]{"C","D","E","F"}) check(!columns.get(name).textLength().isPresent());
        check(columns.get("C").precision == 12 && columns.get("C").scale == 2);
        for (int width : new int[]{-1, 0, Integer.MAX_VALUE})
            check(!new DestinationColumn("T","VARCHAR",Types.VARCHAR,width,0,0).textLength().isPresent());
        for (String name : new String[]{"text","VARCHAR(MAX)","", "unknown"})
            check(!new DestinationColumn("T",name,Types.VARCHAR,65535,0,0).textLength().isPresent());
        check(new DestinationColumn("N","nvarchar",Types.NVARCHAR,27,0,0).textLength().getAsInt() == 27);
        ResultSetMetaData limited = (ResultSetMetaData)Proxy.newProxyInstance(
                TableMetadataCacheTest.class.getClassLoader(), new Class[]{ResultSetMetaData.class},
                (proxy, method, params) -> {
                    switch (method.getName()) {
                        case "getColumnName": return "T";
                        case "getColumnType": return Types.VARCHAR;
                        case "getColumnTypeName": return "varchar";
                        default: throw new SQLFeatureNotSupportedException();
                    }
                });
        check(!DestinationColumn.read(limited,1).textLength().isPresent());
        ValueMetaInterface text = new ValueMetaString("label");
        TableMetadataCache.Lookup mapping = new TableMetadataCache.Lookup("Local","PUBLIC","WIDTHS",
                new String[]{"second","first"},new String[]{"B","A"},new ValueMetaInterface[]{text,text});
        DestinationColumn[] mapped = mapping.resolveColumns(db,TableMetadataCache.OFF,false);
        check(mapped[0].textLength().getAsInt()==7 && mapped[1].textLength().getAsInt()==35);
    }

    public static void main(String[] args) throws Exception {
        java.util.Set<String> names = new java.util.LinkedHashSet<>(java.util.Arrays.asList("A&B", "X,Y", "Z<1"));
        LengthSettings lengths = LengthSettings.repository(new LengthSettings(false, names).xml());
        check(!lengths.enabled && lengths.targets.equals(names));
        check(LengthSettings.repository(null) == LengthSettings.OFF);
        check(LengthSettings.read(null) == LengthSettings.OFF);
        String url = "jdbc:h2:mem:cache";
        AtomicInteger queries = new AtomicInteger();
        try (Connection db = DriverManager.getConnection(url, "sa", "secret"); Statement s = db.createStatement()) {
            lengths(db, s);
            s.execute("CREATE TABLE T (TXT VARCHAR(50) NOT NULL)");
            s.execute("CREATE TABLE U (TXT INTEGER)");
            s.execute("INSERT INTO T VALUES ('customer-record')");
            Connection c = (Connection)Proxy.newProxyInstance(TableMetadataCacheTest.class.getClassLoader(),
                    new Class[]{Connection.class}, (proxy, method, params) -> {
                        if (method.getName().equals("createStatement")) queries.incrementAndGet();
                        try { return method.invoke(db,params); }
                        catch (InvocationTargetException e) { throw e.getCause(); }
                    });
            ValueMetaInterface text = new ValueMetaString("label");
            TableMetadataCache.Lookup lookup = lookup("Local","T","label",text);
            TableMetadataCache stored = lookup.capture(c,false);
            String xml = stored.xml();
            check(!xml.contains(url) && !xml.contains("secret") && !xml.contains("customer-record"));
            check(xml.contains("<precision>50</precision>"));
            TableMetadataCache copy = TableMetadataCache.read(XMLHandler.loadXMLString(xml,TableMetadataCache.TAG));
            check(copy.enabled && !copy.validate);
            DestinationColumn[] cached = lookup.resolveColumns(c,copy,false);
            check(cached[0].textLength().getAsInt()==50);
            cached[0] = null;
            check(lookup.resolveColumns(c,TableMetadataCache.repository(xml),false)[0].textLength().getAsInt()==50);
            check(lookup.resolve(c,copy,false)[0] == Types.VARCHAR);
            check(lookup.resolve(c,TableMetadataCache.repository(xml),false)[0] == Types.VARCHAR);
            check(queries.get()==1);
            check(lookup("Other","T","label",text).resolve(c,copy,false)[0]==Types.VARCHAR);
            check(lookup("Local","U","label",text).resolve(c,copy,false)[0]==Types.INTEGER);
            lookup("Local","T","new_label",text).resolve(c,copy,false);
            lookup("Local","T","label",new ValueMetaInteger("label")).resolve(c,copy,false);
            lookup.resolve(c,TableMetadataCache.OFF,false);
            lookup.resolve(c,TableMetadataCache.repository(xml.replace("<version>1","<version>9")),false);
            lookup.resolve(c,TableMetadataCache.repository(xml.replace("<precision>50","<precision>20")),false);
            check(queries.get()==8);
            Connection legacy = (Connection)Proxy.newProxyInstance(TableMetadataCacheTest.class.getClassLoader(),
                    new Class[]{Connection.class}, (proxy, method, params) -> {
                        if (method.getName().equals("getCatalog")) throw new SQLFeatureNotSupportedException();
                        return method.invoke(c,params);
                    });
            check(lookup.resolve(legacy,copy,false)[0]==Types.VARCHAR);
            check(queries.get()==9);
            TableMetadataCache validated = lookup.capture(c,true);
            lookup.resolve(c,validated,false);
            check(queries.get()==11);
            s.execute("ALTER TABLE T ALTER COLUMN TXT VARCHAR(70) NOT NULL");
            check(lookup.resolveColumns(c,TableMetadataCache.OFF,false)[0].textLength().getAsInt()==70);
            try {
                lookup.resolveColumns(c,validated,false);
                throw new AssertionError("Changed width accepted");
            } catch (TableMetadataCache.Changed expected) { }
            changed(lookup,c,validated,false);
            changed(lookup,c,copy,true);
            check(lookup.resolve(c,lookup.capture(c,true),false)[0]==Types.VARCHAR);
            try(ResultSet r=s.executeQuery("SELECT TXT FROM T")) {
                check(r.next() && "customer-record".equals(r.getString(1)));
            }
        }
        System.out.println("Table metadata cache passed");
    }
}
