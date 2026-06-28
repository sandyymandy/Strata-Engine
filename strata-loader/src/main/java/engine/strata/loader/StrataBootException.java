package engine.strata.loader;

/**
 * Thrown when the Loader encounters an unrecoverable error during any phase
 * of the boot sequence.
 *
 * <p>Per the spec's <em>Fail-Fast</em> directive, this exception is never
 * caught to attempt a safe fallback — it propagates to
 * {@link StrataMain#main} and terminates the process with a descriptive
 * stack trace.
 */
public final class StrataBootException extends RuntimeException {

    /**
     * @param message a clear, actionable description of the failure.
     */
    public StrataBootException(String message) {
        super(message);
    }

    /**
     * @param message a clear, actionable description of the failure.
     * @param cause   the underlying exception that triggered this failure.
     */
    public StrataBootException(String message, Throwable cause) {
        super(message, cause);
    }
}
