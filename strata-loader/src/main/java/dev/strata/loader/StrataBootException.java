//==============================
// StrataBootException
//==============================
package dev.strata.loader;

/*
 * Thrown when the Loader encounters an unrecoverable error during any phase
 * of the boot sequence.
 *
 * Per the spec's Fail-Fast directive, this exception is never caught to
 * attempt a safe fallback — it propagates to StrataMain#main and terminates
 * the process with a descriptive stack trace.
 */
public final class StrataBootException extends RuntimeException {

    public StrataBootException(String message) {
        super(message);
    }

    public StrataBootException(String message, Throwable cause) {
        super(message, cause);
    }
}
