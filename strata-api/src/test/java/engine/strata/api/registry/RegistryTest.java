package engine.strata.api.registry;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// RegistryTest
// ===============================================================

/**
 * Covers the {@link Registry} contract addons compile against: instance
 * registration, identity lookup, and the freeze boundary.
 *
 * <p>The real backing store lives in {@code strata-loader}, which the API must
 * not depend on, so these tests install a minimal in-test store through the same
 * {@link Registry.BackingStoreProvider} bridge the loader uses. That the bridge
 * is substitutable at all is itself part of what is being verified.
 */
final class RegistryTest {

    /** Minimal stand-in for the loader's {@code SimpleRegistry}. */
    private static final class TestStore<V> implements Registry.BackingStore<V> {

        private final Map<Identifier, V> byKey = new LinkedHashMap<>();
        private final Map<V, Identifier> byValue = new IdentityHashMap<>();
        private boolean frozen;

        @Override
        public void put(Identifier id, V value) {
            if (frozen) {
                throw new IllegalStateException("frozen");
            }
            if (byKey.containsKey(id)) {
                throw new IllegalArgumentException("duplicate " + id);
            }
            byKey.put(id, value);
            byValue.put(value, id);
        }

        @Override public V get(Identifier id) { return byKey.get(id); }
        @Override public Optional<Identifier> getKey(V v) { return Optional.ofNullable(byValue.get(v)); }
        @Override public Collection<V> values() { return byKey.values(); }
        @Override public Set<Identifier> keySet() { return byKey.keySet(); }
        @Override public int size() { return byKey.size(); }
        @Override public boolean isFrozen() { return frozen; }

        void freeze() { frozen = true; }
    }

    /** One store per registry id, mirroring {@code RegistryManager}. */
    private static final Map<Identifier, TestStore<?>> STORES = new HashMap<>();

    @BeforeAll
    static void installProvider() {
        Registry.init(new Registry.BackingStoreProvider() {
            @SuppressWarnings("unchecked")
            @Override
            public <V> Registry.BackingStore<V> getStore(Registry<V> registry) {
                return (Registry.BackingStore<V>) STORES.computeIfAbsent(
                        registry.getRegistryId(), id -> new TestStore<>());
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static TestStore<String> storeOf(Registry<String> registry) {
        return (TestStore<String>) STORES.get(registry.getRegistryId());
    }

    private static Registry<String> freshRegistry(String name) {
        return Registry.create(Identifier.ofEngine(name));
    }

    // ===============================================================
    // Registration
    // ===============================================================

    @Test
    void registerReturnsTheEntryForInlineFieldAssignment() {
        Registry<String> registry = freshRegistry("inline");
        String entry = "value";

        String returned = registry.register(Identifier.ofEngine("a"), entry);

        assertSame(entry, returned,
                "register must return its argument so it can be inlined into a constant");
    }

    @Test
    void registeredEntryIsRetrievableBothWays() {
        Registry<String> registry = freshRegistry("roundtrip");
        Identifier id = Identifier.ofEngine("stone");

        registry.register(id, "stone_value");

        assertEquals("stone_value", registry.get(id));
        assertEquals(Optional.of(id), registry.getKey("stone_value"));
        assertEquals(1, registry.size());
        assertTrue(registry.keySet().contains(id));
    }

    @Test
    void duplicateIdentifierIsRejected() {
        Registry<String> registry = freshRegistry("duplicate");
        Identifier id = Identifier.ofEngine("dupe");
        registry.register(id, "first");

        assertThrows(IllegalArgumentException.class,
                () -> registry.register(id, "second"),
                "a second registration under the same id must fail rather than overwrite");
    }

    @Test
    void insertionOrderIsPreserved() {
        Registry<String> registry = freshRegistry("ordering");
        registry.register(Identifier.ofEngine("first"), "1");
        registry.register(Identifier.ofEngine("second"), "2");
        registry.register(Identifier.ofEngine("third"), "3");

        /*
         * Numeric ids are derived from this order and are written into chunk
         * storage and the network protocol, so a store that reordered entries
         * would silently reinterpret saved worlds.
         */
        assertEquals("[strata:first, strata:second, strata:third]",
                registry.keySet().toString());
    }

    // ===============================================================
    // Freeze boundary
    // ===============================================================

    @Test
    void registryReportsUnfrozenBeforeFreeze() {
        Registry<String> registry = freshRegistry("open");
        registry.register(Identifier.ofEngine("x"), "x");

        assertFalse(registry.isFrozen());
    }

    @Test
    void registrationAfterFreezeFailsLoudly() {
        Registry<String> registry = freshRegistry("frozen");
        registry.register(Identifier.ofEngine("early"), "early");
        storeOf(registry).freeze();

        assertTrue(registry.isFrozen());
        assertThrows(IllegalStateException.class,
                () -> registry.register(Identifier.ofEngine("late"), "late"),
                "late registration would shift numeric ids and must fail fast");
    }

    @Test
    void readsStillWorkAfterFreeze() {
        Registry<String> registry = freshRegistry("frozen_reads");
        Identifier id = Identifier.ofEngine("entry");
        registry.register(id, "value");
        storeOf(registry).freeze();

        assertEquals("value", registry.get(id));
        assertEquals(1, registry.size());
    }

    // ===============================================================
    // Deprecated static form
    // ===============================================================

    @Test
    @SuppressWarnings("deprecation")
    void deprecatedStaticFormDelegatesToTheInstanceForm() {
        Registry<String> registry = freshRegistry("legacy");
        Identifier id = Identifier.ofEngine("legacy_entry");

        String returned = Registry.register(registry, id, "legacy_value");

        assertEquals("legacy_value", returned);
        assertEquals("legacy_value", registry.get(id),
                "existing call sites must keep working while they migrate");
    }
}
