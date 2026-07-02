package engine.strata.loader.registry;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Singleton manager for all named {@link Registry} instances.
 *
 * <p>Each registry is keyed by an {@link Identifier}, giving registries the
 * same namespace protection as everything else in the engine. Engine-built-in
 * registries live under the {@code strata} namespace (e.g. {@code strata:blocks},
 * {@code strata:items}); plugins create their own under their own namespace.
 *
 * <p>Plugins access registries through this class:
 * <pre>{@code
 * Identifier blocksId = Identifier.ofEngine("blocks");  // strata:blocks
 * Registry<Block> blocks = RegistryManager.INSTANCE.getRegistry(blocksId, Block.class);
 * blocks.register(Identifier.of("my_plugin:stone"), new Block(...));
 * }</pre>
 *
 * <p>All registries are frozen at the end of Phase 1 Boot when the Loader
 * calls {@link #freezeAll()}. No further registrations are accepted after that point.
 */
public final class RegistryManager {

    private static final Logger LOG = StrataLogger.get(RegistryManager.class);

    /** The single shared instance. */
    public static final RegistryManager INSTANCE = new RegistryManager();

    private final Map<Identifier, SimpleRegistry<?>> registries = new LinkedHashMap<>();

    private RegistryManager() {}

    // ===============================================================
    // Registry Access
    // ===============================================================

    /**
     * Returns (or lazily creates) a registry for the given {@link Identifier}.
     *
     * <p>Engine built-in registries should use {@link Identifier#ofEngine(String)}
     * (e.g. {@code Identifier.ofEngine("blocks")} → {@code strata:blocks}).
     * Plugins should use their own namespace to avoid collisions.
     *
     * @param <V>  the value type.
     * @param id   the namespaced registry {@link Identifier}.
     * @param type the value class; used only for type safety and not stored.
     * @return the existing or newly created {@link Registry}.
     */
    @SuppressWarnings("unchecked")
    public synchronized <V> Registry<V> getRegistry(Identifier id, Class<V> type) {
        return (Registry<V>) registries.computeIfAbsent(id, key -> {
            LOG.info("[RegistryManager] - Created - Registry '{}'.", key);
            return new SimpleRegistry<>(key.toString());
        });
    }

    /**
     * Returns the registry for the given {@link Identifier}, or
     * {@link Optional#empty()} if it has not been created yet.
     *
     * @param <V> the value type.
     * @param id  the namespaced registry {@link Identifier}.
     * @return an {@link Optional} containing the registry, or empty.
     */
    @SuppressWarnings("unchecked")
    public synchronized <V> Optional<Registry<V>> findRegistry(Identifier id) {
        return Optional.ofNullable((Registry<V>) registries.get(id));
    }

    /**
     * Validates that a required registry exists, throwing immediately if not.
     *
     * @param id the registry {@link Identifier} to check.
     * @throws StrataBootException if the registry has not been created.
     */
    public void requireRegistry(Identifier id) {
        if (!registries.containsKey(id)) {
            throw new StrataBootException(
                "[RegistryManager] - Fatal - Required registry '" + id + "' does not exist. "
                + "Ensure the Base Plugin registers it during onInitialize.");
        }
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Freezes every registry managed by this instance.
     * Called by the Loader at the end of Phase 1.
     */
    public synchronized void freezeAll() {
        LOG.info("[RegistryManager] - Freezing - Locking {} registry/ies.", registries.size());
        registries.values().forEach(SimpleRegistry::freeze);
        LOG.info("[RegistryManager] - Frozen - All registries are now immutable.");
    }

    /**
     * Returns an unmodifiable snapshot of all registry identifiers to instances.
     *
     * @return an unmodifiable {@link Map} of {@link Identifier} → {@link SimpleRegistry}.
     */
    public Map<Identifier, SimpleRegistry<?>> all() {
        return Collections.unmodifiableMap(registries);
    }
}
