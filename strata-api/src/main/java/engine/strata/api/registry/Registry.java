package engine.strata.api.registry;

import engine.strata.api.registry.Identifier;
import java.util.Collection;
import java.util.Optional;
import java.util.Set;

/**
 * A generic, namespaced registry.
 *
 * <p>Plugins use this class via static reference constants to access and register game content.
 * All mutations flow through an injected internal provider to keep the storage implementation
 * decoupled inside the engine loader layer.</p>
 *
 * @param <T> the type of values stored in this registry.
 */
public final class Registry<T> {

    private final Identifier registryId;
    private static BackingStoreProvider provider;

    /**
     * Internal constructor. Registries are declared in the API but managed by the engine provider.
     */
    private Registry(Identifier registryId) {
        this.registryId = registryId;
    }

    // ===============================================================
    // Bridge Initialization (Called only by strata-loader)
    // ===============================================================

    /**
     * Initializes the static backing provider link.
     * Called exactly once by the loader bootstrap sequence.
     */
    public static void init(BackingStoreProvider implementation) {
        if (provider != null) {
            throw new IllegalStateException("[Registry] - Error - Backing provider already initialized!");
        }
        provider = implementation;
    }

    /**
     * Creates a new managed registry wrapper container.
     */
    public static <V> Registry<V> create(Identifier id) {
        return new Registry<>(id);
    }

    // ===============================================================
    // Static API Contract
    // ===============================================================

    /**
     * The static entry point for all registrations. Safe to call during Phase 1 initialization.
     *
     * @throws IllegalStateException if called after the registry system has frozen.
     */
    public static <V, E extends V> E register(Registry<V> registry, Identifier id, E entry) {
        if (provider == null) {
            throw new IllegalStateException("[Registry] - Error - Registries are not available yet!");
        }
        provider.getStore(registry).put(id, entry);
        return entry;
    }

    // ===============================================================
    // Instance Retrieval API
    // ===============================================================

    public T get(Identifier id) {
        return provider.getStore(this).get(id);
    }

    public Optional<Identifier> getKey(T value) {
        return provider.getStore(this).getKey(value);
    }

    public Collection<T> values() {
        return provider.getStore(this).values();
    }

    public Set<Identifier> keySet() {
        return provider.getStore(this).keySet();
    }

    public int size() {
        return provider.getStore(this).size();
    }

    public Identifier getRegistryId() {
        return registryId;
    }

    // ===============================================================
    // Internal Bridge Interfaces
    // ===============================================================

    public interface BackingStoreProvider {
        <V> BackingStore<V> getStore(Registry<V> registry);
    }

    public interface BackingStore<V> {
        void put(Identifier id, V value);
        V get(Identifier id);
        Optional<Identifier> getKey(V value);
        Collection<V> values();
        Set<Identifier> keySet();
        int size();
    }
}