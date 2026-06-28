//==============================
// Registry
//==============================
package dev.strata.core.registry;

import java.util.Optional;
import java.util.Set;

/*
 * A generic, namespaced registry.
 *
 * Registries are open during Phase 1 (Boot / onInitialize) and become frozen
 * once the engine transitions to Phase 2 (Load). Any attempt to register after
 * the freeze throws IllegalStateException.
 *
 * @param <V> the type of values stored in this registry.
 */
public interface Registry<V> {

    /* Registers value under the given Identifier. Returns the same value for chaining.
     * Throws IllegalStateException if the registry is frozen.
     * Throws IllegalArgumentException if the Identifier is already registered. */
    V register(Identifier id, V value);

    /* Looks up a value by its Identifier. */
    Optional<V> get(Identifier id);

    /* Returns the Identifier that value was registered under, or empty. */
    Optional<Identifier> getKey(V value);

    /* Returns an immutable snapshot of all registered Identifiers. */
    Set<Identifier> keySet();

    /* Prevents further registrations. Called by the Loader at the end of Boot. */
    void freeze();

    /* Returns true if no further registrations are accepted. */
    boolean isFrozen();
}
