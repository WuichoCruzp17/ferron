package ferron.database.jdbc;

import ferron.database.core.*;
import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static ferron.database.jdbc.KeySql.Operation.*;

class KeySqlTest {
    Connection db;
    Statement s;
    WritePlan plan = new WritePlan(null,"T",Arrays.asList(new WritePlan.Column(0,"ID"),
            new WritePlan.Column(1,"TXT"),new WritePlan.Column(2,"TENANT")),WritePlan.Transaction.WRITER_MANAGED);

    @BeforeEach void setup() throws Exception {
        db=DriverManager.getConnection("jdbc:h2:mem:");
        s=db.createStatement();
        s.execute("CREATE TABLE T(ID INT, TXT VARCHAR(20), TENANT INT, PRIMARY KEY(ID,TENANT))");
        s.execute("INSERT INTO T VALUES(1,'old',1),(1,'other',2)");
    }
    @AfterEach void close() throws Exception { db.close(); }

    WriteStrategy writer(KeySql.Operation op,String keys,WriteSelection.Mode mode) throws Exception {
        return WriteSelection.keyed(db,plan,new int[]{Types.INTEGER,Types.VARCHAR,Types.INTEGER},
                100,mode,op,keys).strategy;
    }
    void execute(WriteStrategy writer,Object[]... rows) throws Exception {
        assertEquals(rows.length,new WriteExecutor(writer).execute(plan,Arrays.asList(rows),()->false).committed);
    }
    String values() throws Exception {
        StringBuilder out=new StringBuilder();
        try(ResultSet r=s.executeQuery("SELECT TXT FROM T ORDER BY ID,TENANT")) {
            while(r.next()) out.append(r.getString(1)).append('/');
        }
        return out.toString();
    }
    @Test void compositeUpdateAndDelete() throws Exception {
        execute(writer(UPDATE,"TENANT, ID",WriteSelection.Mode.AUTO),new Object[]{1,"new",2});
        assertEquals("old/new/",values());
        execute(writer(DELETE,"ID,TENANT",WriteSelection.Mode.JDBC),new Object[]{1,null,1});
        assertEquals("new/",values());
    }
    @Test void upsert() throws Exception {
        execute(writer(UPSERT,"ID,TENANT",WriteSelection.Mode.BATCH),new Object[]{1,"changed",1},new Object[]{2,"added",1});
        assertEquals("changed/other/added/",values());
    }
    @Test void singleKey() throws Exception {
        execute(writer(DELETE,"TENANT",WriteSelection.Mode.AUTO),new Object[]{null,null,1});
        assertEquals("other/",values());
    }
    @Test void invalidKeys() throws Exception {
        for(String key:Arrays.asList("","ID,","ID,ID","missing","ID,TXT,TENANT"))
            assertThrows(IllegalArgumentException.class,()->writer(UPDATE,key,WriteSelection.Mode.AUTO));
        assertThrows(SQLFeatureNotSupportedException.class,()->writer(DELETE,"ID",WriteSelection.Mode.BULK));
        assertThrows(WriteFailure.class,()->execute(writer(DELETE,"ID",WriteSelection.Mode.AUTO),new Object[]{null,null,1}));
        assertEquals("old/other/",values());
    }
    @Test void rollback() throws Exception {
        assertThrows(WriteFailure.class,()->execute(writer(DELETE,"ID",WriteSelection.Mode.JDBC),new Object[]{1,null,1}));
        assertThrows(WriteFailure.class,()->execute(writer(UPDATE,"ID,TENANT",WriteSelection.Mode.BATCH),
                new Object[]{1,"changed",1},new Object[]{9,"missing",1}));
        assertEquals("old/other/",values());
        assertTrue(db.getAutoCommit());
    }
    @Test void dialects() {
        JdbcDialect dialect=JdbcDialect.schema("\"");
        assertTrue(new KeySql(plan,dialect,"PostgreSQL",UPSERT,"ID,TENANT").sql
            .endsWith("ON CONFLICT (\"ID\", \"TENANT\") DO UPDATE SET \"TXT\" = EXCLUDED.\"TXT\""));
        assertThrows(IllegalArgumentException.class,()->new KeySql(plan,dialect,"Other",UPSERT,"ID"));
    }
}
