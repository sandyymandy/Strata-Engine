package engine.strata.loader.registry;

import engine.strata.core.api.registry.Identifier;
import engine.strata.core.api.registry.Registry;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.*;

/**
 * A simple, thread-safe {@link Registry} implementation backed by
 * {@link LinkedHashMap LinkedHashMaps} (insertion-ordered).
 *
 * <p>Registries remain <em>open</em> during Phase 1 (Boot / {@code onInitialize})
 * and are frozen by the Loader at the end of Boot via
 * {@link RegistryManager#freezeAll()}. Any attempt to register after the freeze
 * throws {@link IllegalStateException}.
 *
 * @param <V> the value type.
 */
public final class SimpleRegistry<V> implements Registry<V> {

    private static final Logger LOG = StrataLogger.get(SimpleRegistry.class);

    private final String registryName;

    private final Map<Identifier, V> byKey   = new LinkedHashMap<>();
    private final Map<V, Identifier> byValue = new IdentityHashMap<>();

    private volatile boolean frozen = false;

    /**
     * @param registryName a human-readable name for this registry (e.g. {@code "blocks"}).
     */
    public SimpleRegistry(String registryName) {
        this.registryName = registryName;
    }

    // ===============================================================
    // Registry Contract
    // ===============================================================

    @Override
    public synchronized V register(Identifier id, V value) {
        checkNotFrozen();
        if (id == null)    throw new NullPointerException("id must not be null");
        if (value == null) throw new NullPointerException("value must not be null");

        if (byKey.containsKey(id)) {
            throw new IllegalArgumentException(
                "[SimpleRegistry] - Error - Duplicate key '" + id
                + "' in registry '" + registryName + "'.");
        }

        byKey.put(id, value);
        byValue.put(value, id);
        LOG.debug("[SimpleRegistry] - Registered - '{}' in registry '{}'.", id, registryName);
        return value;
    }

    @Override
    public Optional<V> get(Identifier id) {
        return Optional.ofNullable(byKey.get(id));
    }

    @Override
    public Optional<Identifier> getKey(V value) {
        return Optional.ofNullable(byValue.get(value));
    }

    @Override
    public Set<Identifier> keySet() {
        return Collections.unmodifiableSet(byKey.keySet());
    }

    @Override
    public synchronized void freeze() {
        if (!frozen) {
            frozen = true;
            LOG.info("[SimpleRegistry] - Frozen - Registry '{}' locked with {} entries.",
                registryName, byKey.size());
        }
    }

    @Override
    public boolean isFrozen() { return frozen; }

    // ===============================================================
    // Helpers
    // ===============================================================

    private void checkNotFrozen() {
        if (frozen) {
            throw new IllegalStateException(
                "[SimpleRegistry] - Error - Registry '" + registryName
                + "' is frozen. Registration is closed.");
        }
    }

    @Override
    public String toString() {
        return "SimpleRegistry[" + registryName + ", entries=" + byKey.size()
            + ", frozen=" + frozen + "]";
    }
}
