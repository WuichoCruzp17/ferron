package ferron.pentaho.output;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.core.row.ValueMetaInterface;

/** Prepared once per step copy, in destination mapping order. */
final class LengthValidator {
    private static final class Rule {
        final String target;
        final int index;
        final TextLimit limit;
        long rejected;
        final ValueMetaInterface decoder;

        Rule(String target, int index, TextLimit limit, ValueMetaInterface field) {
            this.target = target;
            this.index = index;
            this.limit = limit;
            decoder = field.getStorageType() == ValueMetaInterface.STORAGE_TYPE_NORMAL ? null : field;
        }
    }

    static final class Failure {
        final String target;
        final int limit;
        final long actual;
        final TextLimit.Unit unit;

        Failure(Rule rule, long actual) {
            target = rule.target;
            limit = rule.limit.maximum;
            unit = rule.limit.unit;
            this.actual = actual;
        }
    }

    private final Rule[] rules;

    private LengthValidator(List<Rule> rules) {
        this.rules = rules.toArray(new Rule[0]);
    }

    static LengthValidator prepare(Set<String> selected, String[] targets, TextLimit[] limits,
                                   int[] indexes, ValueMetaInterface[] fields) {
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < targets.length; i++) {
            if (limits[i] != null && selected.contains(targets[i]) && fields[i].getType() == ValueMetaInterface.TYPE_STRING)
                rules.add(new Rule(targets[i], indexes[i], limits[i], fields[i]));
        }
        return rules.isEmpty() ? null : new LengthValidator(rules);
    }

    int size() { return rules.length; }

    String summary(long received) {
        LengthSummary summary = new LengthSummary();
        for (Rule rule : rules) summary.add(rule.target, rule.rejected);
        return summary.format(received);
    }

    Failure firstFailure(Object[] row) throws KettleException {
        for (Rule rule : rules) {
            Object value = row[rule.index];
            if (value == null) continue;
            if (rule.decoder != null) value = rule.decoder.convertToNormalStorageType(value);
            if (value == null) continue;
            long actual = rule.limit.excessLength((String)value);
            if (actual > 0) {
                rule.rejected++;
                return new Failure(rule, actual);
            }
        }
        return null;
    }
}
