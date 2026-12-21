package ferron.pentaho.output;

import java.lang.reflect.Proxy;
import java.sql.Types;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.pentaho.di.core.row.ValueMetaInterface;
import org.pentaho.di.core.row.value.ValueMetaString;

public final class LengthValidatorTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        AtomicInteger reads = new AtomicInteger();
        ValueMetaInterface lazy = (ValueMetaInterface)Proxy.newProxyInstance(
                LengthValidatorTest.class.getClassLoader(), new Class[]{ValueMetaInterface.class},
                (proxy, method, params) -> {
                    switch (method.getName()) {
                        case "getType": return ValueMetaInterface.TYPE_STRING;
                        case "getStorageType": return ValueMetaInterface.STORAGE_TYPE_BINARY_STRING;
                        case "convertToNormalStorageType":
                            reads.incrementAndGet();
                            return new String((byte[])params[0], "UTF-8");
                        default: throw new AssertionError(method.getName());
                    }
                });
        DestinationColumn[] columns = {
            new DestinationColumn("A", "VARCHAR", Types.VARCHAR, 2, 0, 1),
            new DestinationColumn("B", "CHAR", Types.CHAR, 1, 0, 1)
        };
        int[] indexes = {1, 0};
        ValueMetaInterface[] fields = {new ValueMetaString("a"), lazy};
        Set<String> selected = new LinkedHashSet<>(Arrays.asList("B", "A"));
        LengthValidator validator = LengthValidator.prepare(selected, columns, indexes, fields);
        byte[] bad = {65, 66};
        LengthValidator.Failure failure = validator.firstFailure(new Object[]{bad, "abc"});
        check(reads.get() == 0 && failure.target.equals("A") && failure.actual == 3 && failure.limit == 2);
        check(validator.firstFailure(new Object[]{bad, "ab"}).target.equals("B") && reads.get() == 1);
        check(validator.firstFailure(new Object[]{null, null}) == null);
        check(validator.firstFailure(new Object[]{new byte[]{65}, "a\uD83D\uDE00"}) == null);
        selected.remove("B");
        check(LengthValidator.prepare(selected, columns, indexes, fields)
                .firstFailure(new Object[]{bad, ""}) == null && reads.get() == 2);
        selected.clear();
        check(LengthValidator.prepare(selected, columns, indexes, fields) == null);
        System.out.println("Fail-fast length validation passed");
    }
}
