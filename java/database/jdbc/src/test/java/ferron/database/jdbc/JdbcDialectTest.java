package ferron.database.jdbc;

import ferron.database.core.WritePlan;
import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JdbcDialectTest {
    private JdbcDialect dialect(boolean schemas, boolean catalogs, String quote, String sep, boolean prefix)
            throws SQLException {
        return JdbcDialect.detect((DatabaseMetaData) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{DatabaseMetaData.class}, (p, method, args) -> {
                switch (method.getName()) {
                    case "supportsSchemasInDataManipulation": return schemas;
                    case "supportsCatalogsInDataManipulation": return catalogs;
                    case "getIdentifierQuoteString": return quote;
                    case "getCatalogSeparator": return sep;
                    case "isCatalogAtStart": return prefix;
                    default: throw new AssertionError(method.getName());
                }
            }));
    }

    @Test void catalogInsert() throws Exception {
        WritePlan plan = new WritePlan("sales", "order", Collections.singletonList(
                new WritePlan.Column(0, "select")), WritePlan.Transaction.WRITER_MANAGED);
        assertEquals("INSERT INTO `sales`.`order` (`select`) VALUES (?)",
                InsertSql.build(plan, dialect(false,true,"`",".",true)));
    }

    @Test void postfixCatalogAndSchemaPriority() throws Exception {
        assertEquals("[Order Details]@[Sales]", dialect(false,true,"[","@",false).table("Sales","Order Details"));
        assertEquals("[Sales].[Order Details]", dialect(true,true,"[","@",false).table("Sales","Order Details"));
    }

    @Test void cannotDropExplicitQualifier() throws Exception {
        JdbcDialect plain = dialect(false,false," ",null,true);
        assertEquals("items", plain.table(null,"items"));
        assertThrows(IllegalArgumentException.class, () -> plain.table("other","items"));
        assertThrows(IllegalArgumentException.class, () -> plain.table(null,"other.items"));
        assertThrows(IllegalArgumentException.class, () -> dialect(false,true,"`","",true).table("other","items"));
        assertThrows(IllegalArgumentException.class, () -> dialect(true,false,"[",null,true).table("x]","items"));
    }
}
