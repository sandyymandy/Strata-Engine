package dev.strata.core.registry;

import java.util.Optional;
import java.util.Set;

/**
 * A generic, namespaced registry.
 *
 * <p>Registries are <em>open</em> during Phase 1 (Boot / onInitialize) and
 * become <em>frozen</em> once the engine transitions to Phase 2 (Load).
 * Any attempt to register after the freeze throws
 * {@link IllegalStateException}.
 *
 * @param <V> the type of values stored in this registry.
 */
public interface Registry<V> {

    /**
     * Registers {@code value} under the given {@code id}.
     *
     * @param id    the namespaced key.
     * @param value the object to register.
     * @return the same {@code value} (for chaining / static field assignment).
     * @throws IllegalStateException    if the registry is frozen.
     * @throws IllegalArgumentException if {@code id} is already registered.
     */
    V register(ResourceLocation id, V value);

    /**
     * Looks up a value by its namespaced id.
     *
     * @return an {@link Optional} containing the value, or empty if not found.
     */
    Optional<V> get(ResourceLocation id);

    /**
     * Returns the id that {@code value} was registered under, or empty.
     */
    Optional<ResourceLocation> getKey(V value);

    /**
     * Returns an immutable snapshot of all registered ids.
     */
    Set<ResourceLocation> keySet();

    /**
     * Prevents further registrations.  Called by the Loader at the end of Boot.
     */
    void freeze();

    /** @return {@code true} if no further registrations are accepted. */
    boolean isFrozen();
}
