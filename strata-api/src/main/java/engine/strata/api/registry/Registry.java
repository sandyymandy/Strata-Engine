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
            throw new IllegalStateException("Backing provider already initialized!");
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
     * @deprecated Prefer the instance form {@link #register(Identifier, Object)}, which
     *             reads in the natural order &mdash; {@code Registries.BLOCK.register(id, block)}
     *             rather than {@code Registry.register(Registries.BLOCK, id, block)}.
     *             Retained so existing call sites keep compiling.
     */
    @Deprecated
    public static <V, E extends V> E register(Registry<V> registry, Identifier id, E entry) {
        return registry.register(id, entry);
    }

    // ===============================================================
    // Instance Registration API
    // ===============================================================

    /**
     * Registers an entry under the given identifier.
     *
     * <p>Only valid before the loader freezes the registry system, which happens
     * immediately after the {@code InitializationEntrypoint} stage. Registering
     * later would shift the numeric ids that saved worlds and connected clients
     * resolve through, so it fails loudly rather than corrupting them.
     *
     * @param id    the namespaced identifier to register under.
     * @param entry the value to register.
     * @param <E>   the concrete entry type, returned unchanged for field assignment.
     * @return {@code entry}, so registration can be inlined into a constant declaration.
     * @throws IllegalStateException    if the registry system is unavailable or frozen.
     * @throws IllegalArgumentException if {@code id} is already registered.
     */
    public <E extends T> E register(Identifier id, E entry) {
        requireProvider().getStore(this).put(id, entry);
        return entry;
    }

    /**
     * @return {@code true} once this registry has been frozen and no further
     *         registration is possible.
     */
    public boolean isFrozen() {
        return requireProvider().getStore(this).isFrozen();
    }

    private static BackingStoreProvider requireProvider() {
        if (provider == null) {
            throw new IllegalStateException("Registries are not available yet!");
        }
        return provider;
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

        /** @return {@code true} once this store is frozen against further registration. */
        boolean isFrozen();
    }
}