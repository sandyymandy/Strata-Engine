//==============================
// RegistryManager
//==============================
package dev.strata.loader.registry;

import dev.strata.core.registry.Registry;
import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/*
 * Singleton manager for all named Registry instances.
 *
 * Plugins access registries through this class:
 *
 *   Registry<Block> blocks = RegistryManager.INSTANCE.getRegistry("blocks", Block.class);
 *   blocks.register(Identifier.of("my_plugin", "stone"), new Block(...));
 *
 * All registries are frozen at the end of Phase 1 Boot when the Loader calls
 * freezeAll(). No further registrations are accepted after that point.
 */
public final class RegistryManager {

    private static final Logger LOG = StrataLogger.get(RegistryManager.class);

    /* The single shared instance. */
    public static final RegistryManager INSTANCE = new RegistryManager();

    private final Map<String, SimpleRegistry<?>> registries = new LinkedHashMap<>();

    private RegistryManager() {}

    //==============================
    // Registry Access
    //==============================

    /*
     * Returns (or lazily creates) a registry for the given name.
     *
     * @param <V>  the value type.
     * @param name a unique registry name (e.g. "blocks", "items").
     * @param type the value class (used for type safety only — not stored).
     * @return the existing or newly created Registry.
     */
    @SuppressWarnings("unchecked")
    public synchronized <V> Registry<V> getRegistry(String name, Class<V> type) {
        return (Registry<V>) registries.computeIfAbsent(name, n -> {
            LOG.info("[RegistryManager] - Created - Registry '{}'.", n);
            return new SimpleRegistry<>(n);
        });
    }

    /*
     * Validates that a required registry exists.
     * Throws StrataBootException if not found.
     */
    public void requireRegistry(String name) {
        if (!registries.containsKey(name)) {
            throw new StrataBootException(
                "[RegistryManager] - Fatal - Required registry '" + name + "' does not exist. "
                + "Ensure the Base Plugin registers it during onInitialize.");
        }
    }

    //==============================
    // Lifecycle
    //==============================

    /* Freezes every registry managed by this instance. Called by the Loader at end of Phase 1. */
    public synchronized void freezeAll() {
        LOG.info("[RegistryManager] - Freezing - Locking {} registry/ies.", registries.size());
        registries.values().forEach(SimpleRegistry::freeze);
        LOG.info("[RegistryManager] - Frozen - All registries are now immutable.");
    }

    /* Returns an unmodifiable snapshot of all registry names to instances. */
    public Map<String, SimpleRegistry<?>> all() {
        return Collections.unmodifiableMap(registries);
    }
}
