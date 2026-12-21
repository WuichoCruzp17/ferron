package ferron.database.core;

import java.util.Objects;

/** Adapters report counts even when the connection fails during commit.
 * Do not expose vendor messages, credentials or row contents in logs. */
public final class WriteFailure extends Exception {
    private static final long serialVersionUID = 1L;

    public enum Reason { UNSUPPORTED, INVALID_ROW, CANCELLED, WRITE, COMMIT, INVALID_RESULT }

    public final Reason reason;
    public final WriteResult result;

    public WriteFailure(Reason reason, WriteResult result, Throwable cause) {
        super(Objects.requireNonNull(reason, "reason").name(), cause);
        this.reason = reason;
        this.result = Objects.requireNonNull(result, "result");
    }
}
