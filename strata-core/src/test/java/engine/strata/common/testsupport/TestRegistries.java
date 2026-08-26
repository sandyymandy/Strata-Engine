package engine.strata.common.testsupport;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.block.BlockStates;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

// ===============================================================
// TestRegistries
// ===============================================================

/**
 * Installs the registry backing store and the block-state table a test needs
 * before it can construct a {@link engine.strata.common.world.chunk.Chunk}.
 *
 * <p>The loader normally supplies both: it installs {@code SimpleRegistry} during
 * boot and the state table is built once the registries freeze. A unit test has
 * neither, and without them every voxel written would silently resolve to air
 * &mdash; which is precisely what {@code BlockStates.requireBuilt} exists to catch.
 *
 * <p>Both steps are idempotent and safe to call from every test class, because
 * JUnit shares one JVM: whichever class runs first installs, and the rest find the
 * work already done.
 */
public final class TestRegistries {

    private static final Map<Identifier, Store<?>> STORES = new HashMap<>();

    private TestRegistries() {
    }

    /**
     * Installs a backing store and builds the block-state table if neither is
     * present yet.
     */
    public static void install() {
        try {
            Registry.init(new Registry.BackingStoreProvider() {
                @SuppressWarnings("unchecked")
                @Override
                public <V> Registry.BackingStore<V> getStore(Registry<V> registry) {
                    synchronized (STORES) {
                        return (Registry.BackingStore<V>) STORES.computeIfAbsent(
                                registry.getRegistryId(), id -> new Store<>());
                    }
                }
            });
        } catch (IllegalStateException alreadyInstalled) {
            /* Another test class in this JVM installed one; it serves just as well. */
        }

        if (!BlockStates.isBuilt()) {
            BlockStates.build(BlockRegistry.getAll());
        }
    }

    /** A minimal store: registration and lookup, never frozen. */
    private static final class Store<V> implements Registry.BackingStore<V> {

        private final Map<Identifier, V> byKey = new LinkedHashMap<>();
        private final Map<V, Identifier> byValue = new IdentityHashMap<>();

        @Override public void put(Identifier id, V value) {
            byKey.put(id, value);
            byValue.put(value, id);
        }

        @Override public V get(Identifier id) { return byKey.get(id); }
        @Override public Optional<Identifier> getKey(V value) {
            return Optional.ofNullable(byValue.get(value));
        }
        @Override public Collection<V> values() { return byKey.values(); }
        @Override public Set<Identifier> keySet() { return byKey.keySet(); }
        @Override public int size() { return byKey.size(); }
        @Override public boolean isFrozen() { return false; }
    }
}
