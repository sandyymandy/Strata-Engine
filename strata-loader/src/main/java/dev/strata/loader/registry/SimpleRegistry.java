package dev.strata.loader.registry;

import dev.strata.core.registry.Registry;
import dev.strata.core.registry.ResourceLocation;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.*;

/**
 * A simple, thread-safe {@link Registry} implementation backed by
 * {@link LinkedHashMap}s (insertion-ordered).
 *
 * <p>Registries remain <em>open</em> during Phase 1 (Boot / onInitialize)
 * and are <em>frozen</em> by the Loader at the end of Boot.  Any attempt
 * to register after the freeze throws {@link IllegalStateException}.
 *
 * @param <V> the value type.
 */
public final class SimpleRegistry<V> implements Registry<V> {

    private static final Logger LOG = StrataLogger.get(SimpleRegistry.class);

    private final String registryName;

    private final Map<ResourceLocation, V> byKey = new LinkedHashMap<>();
    private final Map<V, ResourceLocation> byValue = new IdentityHashMap<>();

    private volatile boolean frozen = false;

    public SimpleRegistry(String registryName) {
        this.registryName = registryName;
    }

    // =========================================================================
    // Registry contract
    // =========================================================================

    @Override
    public synchronized V register(ResourceLocation id, V value) {
        checkNotFrozen();
        if (id == null) throw new NullPointerException("id must not be null");
        if (value == null) throw new NullPointerException("value must not be null");

        if (byKey.containsKey(id)) {
            throw new IllegalArgumentException(
                    "Registry '" + registryName + "': duplicate key '" + id + "'.");
        }
        byKey.put(id, value);
        byValue.put(value, id);
        LOG.debug("[Registry:{}] Registered '{}'.", registryName, id);
        return value;
    }

    @Override
    public Optional<V> get(ResourceLocation id) {
        return Optional.ofNullable(byKey.get(id));
    }

    @Override
    public Optional<ResourceLocation> getKey(V value) {
        return Optional.ofNullable(byValue.get(value));
    }

    @Override
    public Set<ResourceLocation> keySet() {
        return Collections.unmodifiableSet(byKey.keySet());
    }

    @Override
    public synchronized void freeze() {
        if (!frozen) {
            frozen = true;
            LOG.info("[Registry:{}] Frozen with {} entries.", registryName, byKey.size());
        }
    }

    @Override
    public boolean isFrozen() {
        return frozen;
    }

    // =========================================================================

    private void checkNotFrozen() {
        if (frozen) {
            throw new IllegalStateException(
                    "Registry '" + registryName + "' is frozen — registration is closed.");
        }
    }

    @Override
    public String toString() {
        return "SimpleRegistry[" + registryName + ", " + byKey.size() + " entries, frozen=" + frozen + "]";
    }
}
