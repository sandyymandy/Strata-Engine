package engine.strata.core.api.registry;

import java.util.Optional;
import java.util.Set;

/**
 * A generic, namespaced registry.
 *
 * <p>Registries are <em>open</em> during Phase 1 (Boot / {@code onInitialize})
 * and become <em>frozen</em> once the engine transitions to Phase 2 (Load).
 * Any attempt to register after the freeze throws {@link IllegalStateException}.
 *
 * @param <V> the type of values stored in this registry.
 */
public interface Registry<V> {

    /**
     * Registers {@code value} under the given {@link Identifier}.
     *
     * @param id    the namespaced key.
     * @param value the object to register.
     * @return the same {@code value} for chaining or static field assignment.
     * @throws IllegalStateException    if the registry is frozen.
     * @throws IllegalArgumentException if {@code id} is already registered.
     */
    V register(Identifier id, V value);

    /**
     * Looks up a value by its {@link Identifier}.
     *
     * @param id the key to look up.
     * @return an {@link Optional} containing the value, or empty if not found.
     */
    Optional<V> get(Identifier id);

    /**
     * Returns the {@link Identifier} that {@code value} was registered under.
     *
     * @param value the registered object.
     * @return an {@link Optional} containing the key, or empty if not registered.
     */
    Optional<Identifier> getKey(V value);

    /**
     * Returns an immutable snapshot of all registered {@link Identifier Identifiers}.
     *
     * @return an unmodifiable {@link Set} of keys.
     */
    Set<Identifier> keySet();

    /**
     * Prevents further registrations. Called by the Loader at the end of Boot.
     */
    void freeze();

    /**
     * Returns {@code true} if this registry is frozen and accepts no further registrations.
     *
     * @return whether the registry is frozen.
     */
    boolean isFrozen();
}
