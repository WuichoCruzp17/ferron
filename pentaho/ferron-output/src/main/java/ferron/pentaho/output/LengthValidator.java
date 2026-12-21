package ferron.pentaho.output;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.core.row.ValueMetaInterface;

/** Prepared once per step copy, in destination mapping order. */
final class LengthValidator {
    private static final class Rule {
        final String target;
        final int index, limit;
        long rejected;
        final ValueMetaInterface decoder;

        Rule(String target, int index, int limit, ValueMetaInterface field) {
            this.target = target;
            this.index = index;
            this.limit = limit;
            decoder = field.getStorageType() == ValueMetaInterface.STORAGE_TYPE_NORMAL ? null : field;
        }
    }

    static final class Failure {
        final String target;
        final int limit, actual;

        Failure(Rule rule, int actual) {
            target = rule.target;
            limit = rule.limit;
            this.actual = actual;
        }
    }

    private final Rule[] rules;

    private LengthValidator(List<Rule> rules) {
        this.rules = rules.toArray(new Rule[0]);
    }

    static LengthValidator prepare(Set<String> selected, DestinationColumn[] columns,
                                   int[] indexes, ValueMetaInterface[] fields) {
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < columns.length; i++) {
            DestinationColumn column = columns[i];
            if (!selected.contains(column.name) || fields[i].getType() != ValueMetaInterface.TYPE_STRING) continue;
            OptionalInt limit = column.textLength();
            if (limit.isPresent()) rules.add(new Rule(column.name, indexes[i], limit.getAsInt(), fields[i]));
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
            String text = (String)value;
            if (text.length() <= rule.limit) continue;
            int actual = text.codePointCount(0, text.length());
            if (actual > rule.limit) {
                rule.rejected++;
                return new Failure(rule, actual);
            }
        }
        return null;
    }
}
