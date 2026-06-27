package dev.strata.loader.registry;

import dev.strata.core.registry.Registry;
import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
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
 * blocks.register(ResourceLocation.of("my_plugin:stone"), new Block(...));
 * }</pre>
 *
 * <p>All registries are frozen at the end of Phase 1 Boot.  The Loader calls
 * {@link #freezeAll()} once all {@code onInitialize()} entrypoints return.
 */
public final class RegistryManager {

    private static final Logger LOG = StrataLogger.get(RegistryManager.class);

    /**
     * The single shared instance.
     */
    public static final RegistryManager INSTANCE = new RegistryManager();

    private final Map<String, SimpleRegistry<?>> registries = new LinkedHashMap<>();

    private RegistryManager() {
    }

    /**
     * Returns (or lazily creates) a registry for the given {@code name}.
     *
     * @param <V>  the value type.
     * @param name a unique registry name (e.g. {@code "blocks"}, {@code "items"}).
     * @param type the value class (used only for type safety — not stored).
     * @return the existing or newly created {@link Registry}.
     */
    @SuppressWarnings("unchecked")
    public synchronized <V> Registry<V> getRegistry(String name, Class<V> type) {
        return (Registry<V>) registries.computeIfAbsent(name, n -> {
            LOG.info("[Registries] Creating registry: '{}'.", n);
            return new SimpleRegistry<>(n);
        });
    }

    /**
     * Freezes every registry managed by this instance.
     * Called by the Loader at the end of Phase 1.
     */
    public synchronized void freezeAll() {
        LOG.info("[Registries] Freezing all {} registry/ies …", registries.size());
        for (SimpleRegistry<?> registry : registries.values()) {
            registry.freeze();
        }
        LOG.info("[Registries] All registries frozen.");
    }

    /**
     * Returns an unmodifiable snapshot of all registry names → instances.
     */
    public Map<String, SimpleRegistry<?>> all() {
        return Collections.unmodifiableMap(registries);
    }

    /**
     * Validates that a required registry exists.
     *
     * @throws StrataBootException if not found.
     */
    public void requireRegistry(String name) {
        if (!registries.containsKey(name)) {
            throw new StrataBootException(
                    "Required registry '" + name + "' does not exist. "
                            + "Ensure the Base Plugin registers it during onInitialize.");
        }
    }
}
