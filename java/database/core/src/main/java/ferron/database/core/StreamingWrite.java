package ferron.database.core;

import java.util.List;
import java.util.function.BooleanSupplier;

/** Optional bounded streaming contract for mapped rows on a dedicated connection.
 * accept and finish return only newly committed rows. close aborts unfinished work. */
public interface StreamingWrite {
    Stream openStream(int commitRows) throws Exception;

    default Stream openStream(int commitRows, int bufferKiB) throws Exception {
        if (bufferKiB != 256) throw new UnsupportedOperationException("Unsupported stream buffer");
        return openStream(commitRows);
    }

    default Stream openStream(int commitRows, int bufferKiB, boolean binary, boolean doubleBuffer)
            throws Exception {
        if (binary || doubleBuffer) throw new UnsupportedOperationException("Unsupported stream options");
        return openStream(commitRows, bufferKiB);
    }

    interface Stream extends AutoCloseable {
        long accept(List<Object[]> mappedRows, BooleanSupplier stopped) throws Exception;
        long finish(BooleanSupplier stopped) throws Exception;
        String profile();
        void close() throws Exception;
    }
}
