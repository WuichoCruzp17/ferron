package ferron.database.adapters.mysql;

import ferron.database.adapters.local.LocalInfile;

public final class MysqlLoad extends LocalInfile {
    public MysqlLoad() { super("com.mysql.cj.jdbc.JdbcConnection"); }

    @Override protected boolean allowed(Object driver) throws ReflectiveOperationException {
        Object properties = call(driver, "getPropertySet");
        Object flag = properties.getClass().getMethod("getBooleanProperty", String.class)
                .invoke(properties, "allowLoadLocalInfile");
        return flag != null && Boolean.TRUE.equals(call(flag, "getValue"));
    }
}
