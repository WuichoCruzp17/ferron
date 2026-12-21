package ferron.database.adapters.mariadb;

import ferron.database.adapters.local.LocalInfile;

public final class MariaLoad extends LocalInfile {
    public MariaLoad() { super("org.mariadb.jdbc.Connection"); }

    @Override protected boolean allowed(Object driver) throws ReflectiveOperationException {
        Object configuration = call(call(driver, "getContext"), "getConf");
        return Boolean.TRUE.equals(call(configuration, "allowLocalInfile"));
    }
}
