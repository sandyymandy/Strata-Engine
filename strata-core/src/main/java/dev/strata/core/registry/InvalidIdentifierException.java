//==============================
// InvalidIdentifierException
//==============================
package dev.strata.core.registry;

/*
 * Thrown when an Identifier is constructed with a namespace or path that
 * contains characters outside the permitted character sets.
 *
 * Namespace valid chars : [a-z0-9_.-]
 * Path valid chars      : [a-z0-9/._-]
 */
public final class InvalidIdentifierException extends RuntimeException {

    public InvalidIdentifierException(String message) {
        super(message);
    }
}
