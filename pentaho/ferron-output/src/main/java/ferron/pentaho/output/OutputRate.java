package ferron.pentaho.output;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.pentaho.di.core.exception.KettleException;

/** Independent per-step budgets. A slow destination never earns burst credit. */
final class OutputRate {
    private final long rows, bytes;
    private long last;

    OutputRate(String rowLimit, String byteLimit) throws KettleException {
        rows = parse(rowLimit, "FERRON_OUTPUT_ROWS_PER_SECOND");
        bytes = parse(byteLimit, "FERRON_OUTPUT_BYTES_PER_SECOND");
        last = System.nanoTime();
    }

    private static long parse(String value, String name) throws KettleException {
        if (value == null || value.trim().isEmpty()) return 0;
        try {
            long n = Long.parseLong(value.trim());
            if (n >= 0) return n;
        } catch (NumberFormatException ignored) { }
        throw new KettleException(name + " requires a non-negative integer");
    }

    static long payload(List<Object[]> batch) {
        long total = 0;
        for (Object[] row : batch) for (Object value : row) {
            if (value == null) continue;
            total += value instanceof byte[] ? ((byte[]) value).length
                    : value.toString().getBytes(StandardCharsets.UTF_8).length;
        }
        return total;
    }

    static long duration(long amount, long rate) {
        return rate == 0 ? 0 : (long)Math.ceil(amount * 1e9 / rate);
    }

    void await(List<Object[]> batch, BooleanSupplier stopped) throws KettleException {
        if (rows == 0 && bytes == 0) return;
        long rowCost = duration(batch.size(), rows);
        long byteCost = bytes == 0 ? 0 : duration(payload(batch), bytes);
        while (true) {
            if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted())
                throw new KettleException("Ferron rate wait cancelled");
            long now = System.nanoTime();
            long remaining = Math.max(rowCost, byteCost) - (now - last);
            if (remaining <= 0) {
                last = now;
                return;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(remaining, 50000000L));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new KettleException("Ferron rate wait interrupted", interrupted);
            }
        }
    }
}
