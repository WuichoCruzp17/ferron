package ferron.pentaho.output;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.StringJoiner;

/** Built once at end of input. No source values are retained or logged. */
final class LengthSummary {
    private final StringJoiner columns = new StringJoiner(", ", "[", "]");
    private long rejected;

    void add(String target, long count) {
        if (count == 0) return;
        rejected += count;
        columns.add(target.replace('\r', ' ').replace('\n', ' ') + "=" + count);
    }

    String format(long received) {
        BigDecimal rate = received == 0 ? BigDecimal.ZERO : BigDecimal.valueOf(rejected)
                .movePointRight(2).divide(BigDecimal.valueOf(received), 8, RoundingMode.HALF_UP);
        String percent = rejected > 0 && rate.signum() == 0 ? "<0.00000001" : rate.stripTrailingZeros().toPlainString();
        return (rejected == 0 ? "" : "WARNING: ") + "Ferron length validation received=" + received
                + " accepted=" + (received - rejected) + " rejected=" + rejected
                + " rejectionRate=" + percent + "% firstFailures=" + columns;
    }
}
