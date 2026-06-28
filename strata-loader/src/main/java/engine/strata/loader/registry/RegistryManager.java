package engine.strata.loader.registry;

import engine.strata.core.api.registry.Registry;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Singleton manager for all named {@link Registry} instances.
 *
 * <p>Plugins access registries through this class:
 * <pre>{@code
 * Registry<Block> blocks = RegistryManager.INSTANCE.getRegistry("blocks", Block.class);
 * blocks.register(Identifier.of("my_plugin", "stone"), new Block(...));
 * }</pre>
 *
 * <p>All registries are frozen at the end of Phase 1 Boot when the Loader
 * calls {@link #freezeAll()}. No further registrations are accepted after that point.
 */
public final class RegistryManager {

    private static final Logger LOG = StrataLogger.get(RegistryManager.class);

    /** The single shared instance. */
    public static final RegistryManager INSTANCE = new RegistryManager();

    private final Map<String, SimpleRegistry<?>> registries = new LinkedHashMap<>();

    private RegistryManager() {}

    // ===============================================================
    // Registry Access
    // ===============================================================

    /**
     * Returns (or lazily creates) a registry for the given {@code name}.
     *
     * @param <V>  the value type.
     * @param name a unique registry name (e.g. {@code "blocks"}, {@code "items"}).
     * @param type the value class; used only for type safety and not stored.
     * @return the existing or newly created {@link Registry}.
     */
    @SuppressWarnings("unchecked")
    public synchronized <V> Registry<V> getRegistry(String name, Class<V> type) {
        return (Registry<V>) registries.computeIfAbsent(name, n -> {
            LOG.info("[RegistryManager] - Created - Registry '{}'.", n);
            return new SimpleRegistry<>(n);
        });
    }

    /**
     * Validates that a required registry exists.
     *
     * @param name the registry name to check.
     * @throws StrataBootException if the registry has not been created.
     */
    public void requireRegistry(String name) {
        if (!registries.containsKey(name)) {
            throw new StrataBootException(
                "[RegistryManager] - Fatal - Required registry '" + name + "' does not exist. "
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
     * Returns an unmodifiable snapshot of all registry names to instances.
     *
     * @return an unmodifiable {@link Map} of name → {@link SimpleRegistry}.
     */
    public Map<String, SimpleRegistry<?>> all() {
        return Collections.unmodifiableMap(registries);
    }
}
