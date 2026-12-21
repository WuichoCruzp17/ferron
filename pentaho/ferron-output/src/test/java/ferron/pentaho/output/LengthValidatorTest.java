package ferron.pentaho.output;

import java.lang.reflect.Proxy;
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
        String emoji = "\uD83D\uDE00";
        TextLimit utf8 = TextLimits.oracleLimit("B", 4, 4, "AL32UTF8");
        check(utf8.excessLength(emoji) == 0 && utf8.excessLength(emoji + "a") == 5);
        check(utf8.excessLength("\u00e9\u00e9")==0 && utf8.excessLength("\u00e9\u6771")==5);
        check(TextLimits.oracleLimit("C", 1, 4, "AL32UTF8").excessLength(emoji)==0);
        check(TextLimits.oracleLimit("B", 5, 5, "UNKNOWN")==null);
        check(new TextLimit(1, TextLimit.Unit.UTF16_UNITS).excessLength(emoji)==2);
        check(new TextLimit(1, TextLimit.Unit.CODE_POINTS).excessLength("e\u0301")==2);
        String[] targets = {"A","B"};
        TextLimit[] limits = {new TextLimit(2, TextLimit.Unit.CODE_POINTS), new TextLimit(1, TextLimit.Unit.CODE_POINTS)};
        int[] indexes = {1, 0};
        ValueMetaInterface[] fields = {new ValueMetaString("a"), lazy};
        Set<String> selected = new LinkedHashSet<>(Arrays.asList("B", "A"));
        LengthValidator validator = LengthValidator.prepare(selected, targets, limits, indexes, fields);
        byte[] bad = {65, 66};
        LengthValidator.Failure failure = validator.firstFailure(new Object[]{bad, "abc"});
        check(reads.get() == 0 && failure.target.equals("A") && failure.actual == 3 && failure.limit == 2);
        check(validator.firstFailure(new Object[]{bad, "ab"}).target.equals("B") && reads.get() == 1);
        check(validator.firstFailure(new Object[]{null, null}) == null);
        check(validator.firstFailure(new Object[]{new byte[]{65}, "a\uD83D\uDE00"}) == null);
        check(validator.summary(4).equals("WARNING: Ferron length validation received=4 accepted=2 "
                + "rejected=2 rejectionRate=50% firstFailures=[A=1, B=1]"));
        LengthSummary summary = new LengthSummary();
        check(summary.format(0).equals("Ferron length validation received=0 accepted=0 rejected=0 "
                + "rejectionRate=0% firstFailures=[]"));
        summary.add("unused", 0);
        summary.add("first_name", 5);
        summary.add("company", 7);
        summary.add("email", 3);
        check(summary.format(2000000).equals("WARNING: Ferron length validation received=2000000 "
                + "accepted=1999985 rejected=15 rejectionRate=0.00075% firstFailures=[first_name=5, company=7, email=3]"));
        check(summary.format(15).contains("accepted=0 rejected=15 rejectionRate=100%"));
        check(summary.format(Long.MAX_VALUE).contains("rejectionRate=<0.00000001%"));
        summary.add("big", 3000000000L);
        check(summary.format(6000000030L).contains("rejected=3000000015 rejectionRate=50%"));
        selected.remove("B");
        check(LengthValidator.prepare(selected, targets, limits, indexes, fields)
                .firstFailure(new Object[]{bad, ""}) == null && reads.get() == 2);
        selected.clear();
        check(LengthValidator.prepare(selected, targets, limits, indexes, fields) == null);
        System.out.println("Fail-fast length validation passed");
    }
}
