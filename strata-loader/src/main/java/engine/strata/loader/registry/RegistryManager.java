package engine.strata.loader.registry;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

/**
 * Coordinates and freezes all engine backing stores for API registries.
 */
public final class RegistryManager implements Registry.BackingStoreProvider {

    private static final Logger LOG = StrataLogger.get(RegistryManager.class);

    public static final RegistryManager INSTANCE = new RegistryManager();

    private final Map<Identifier, SimpleRegistry<?>> stores = new ConcurrentHashMap<>();

    private RegistryManager() {}

    @SuppressWarnings("unchecked")
    @Override
    public <V> Registry.BackingStore<V> getStore(Registry<V> registry) {
        return (SimpleRegistry<V>) stores.computeIfAbsent(registry.getRegistryId(), id -> {
            LOG.info("[RegistryManager] - Allocated - Backing store for registry '{}'.", id);
            return new SimpleRegistry<>(id);
        });
    }

    /**
     * Loops through all instantiated stores and locks modifications down forever.
     */
    public synchronized void freezeAll() {
        LOG.info("[RegistryManager] - Freezing - Locking {} active systems.", stores.size());
        for (SimpleRegistry<?> store : stores.values()) {
            store.freeze();
        }
        LOG.info("[RegistryManager] - Frozen - All engine data boundaries are finalized.");
    }
}