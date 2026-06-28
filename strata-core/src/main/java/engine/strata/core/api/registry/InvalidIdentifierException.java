package engine.strata.core.api.registry;

/**
 * Thrown when an {@link Identifier} is constructed with a namespace or path
 * containing characters outside the permitted character sets.
 *
 * <ul>
 *   <li>Namespace valid chars: {@code [a-z0-9_.-]}</li>
 *   <li>Path valid chars: {@code [a-z0-9/._-]}</li>
 * </ul>
 */
public final class InvalidIdentifierException extends RuntimeException {

    /**
     * @param message a descriptive message including the offending identifier string.
     */
    public InvalidIdentifierException(String message) {
        super(message);
    }
}
