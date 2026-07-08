package engine.strata.loader.registry;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.*;

/**
 * Concrete backing store for an API {@link Registry}. Handles state maps and lock freezing safely.
 */
public final class SimpleRegistry<V> implements Registry.BackingStore<V> {

    private static final Logger LOG = StrataLogger.get(SimpleRegistry.class);

    private final Identifier id;
    private final Map<Identifier, V> byKey = new LinkedHashMap<>();
    private final Map<V, Identifier> byValue = new IdentityHashMap<>();
    private volatile boolean frozen = false;

    public SimpleRegistry(Identifier id) {
        this.id = id;
    }

    @Override
    public synchronized void put(Identifier keyId, V value) {
        if (frozen) {
            throw new IllegalStateException("[Registry] - Error - Registry '" + id + "' is frozen. Registration is closed.");
        }
        if (byKey.containsKey(keyId)) {
            throw new IllegalArgumentException("[Registry] - Error - Duplicate registration key '" + keyId + "' in registry '" + id + "'.");
        }
        byKey.put(keyId, value);
        byValue.put(value, keyId);
        LOG.debug("[Registry] - Registered - '{}' in registry '{}'.", keyId, id);
    }

    @Override
    public V get(Identifier keyId) {
        return byKey.get(keyId);
    }

    @Override
    public Optional<Identifier> getKey(V value) {
        return Optional.ofNullable(byValue.get(value));
    }

    @Override
    public Collection<V> values() {
        return Collections.unmodifiableCollection(byKey.values());
    }

    @Override
    public Set<Identifier> keySet() {
        return Collections.unmodifiableSet(byKey.keySet());
    }

    @Override
    public int size() {
        return byKey.size();
    }

    public synchronized void freeze() {
        if (!frozen) {
            this.frozen = true;
            LOG.info("[Registry] - Frozen - Registry '{}' locked with {} entries.", id, byKey.size());
        }
    }
}