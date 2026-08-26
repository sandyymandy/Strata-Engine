package engine.strata.common.util;

// ===============================================================
// CoreResourceException
// ===============================================================

/**
 * Fatal, unrecoverable failure within a {@code strata-core} infrastructure
 * service, such as mounting or streaming an addon pack.
 *
 * <p>The Loader owns {@code StrataBootException}, but Core cannot depend on the
 * Loader, so Core raises this equivalent fail-fast type. In line with the
 * engine's fail-fast directive it is never caught to attempt a silent fallback;
 * it propagates with an actionable message describing what failed and what the
 * operator can do about it.
 */
public class CoreResourceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public CoreResourceException(String message) {
        super(message);
    }

    public CoreResourceException(String message, Throwable cause) {
        super(message, cause);
    }
}
