package dev.strata.loader;

/**
 * Thrown when the Loader encounters an unrecoverable error during any phase
 * of the boot sequence.
 *
 * <p>Per the spec's <em>Fail-Fast</em> directive, this exception is never
 * caught to attempt a safe fallback — it propagates to
 * {@link StrataMain#main} and terminates the process.
 */
public final class StrataBootException extends RuntimeException {

    public StrataBootException(String message) {
        super(message);
    }

    public StrataBootException(String message, Throwable cause) {
        super(message, cause);
    }
}
