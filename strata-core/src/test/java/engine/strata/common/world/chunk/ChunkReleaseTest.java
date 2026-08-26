package engine.strata.common.world.chunk;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.block.BlockStates;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ChunkReleaseTest
// ===============================================================

/**
 * Regression coverage for the unload-during-generation crash.
 *
 * <p>{@code Chunk.clear()} used to free the voxel arrays with
 * {@code Arrays.fill(layers, null)}. Unloading happens on {@code World}'s
 * streaming executor while generation runs on {@code StrataChunkGen} and meshing
 * on {@code StrataChunkMesh}, none of them sharing a lock, so a chunk unloaded
 * mid-operation had its storage pulled out from under the worker and threw
 * {@code NullPointerException: ... "this.layers[y]" is null} from
 * {@link Chunk#setBlock} or {@link Chunk#getBlock}.
 *
 * <p>{@link Chunk#release()} now leaves the storage intact and only marks the
 * chunk released, which is what these tests pin down.
 */
final class ChunkReleaseTest {

    /**
     * {@link BlockRegistry}'s static initialiser registers through the API
     * registry, which needs a backing store installed by the loader at boot. No
     * loader runs in a unit test, so a minimal store is installed here; without it
     * merely touching {@code BlockRegistry.AIR} fails with
     * {@code ExceptionInInitializerError}.
     */
    @BeforeAll
    static void installRegistryProvider() {
        Map<Identifier, Store<?>> stores = new HashMap<>();
        try {
            Registry.init(new Registry.BackingStoreProvider() {
                @SuppressWarnings("unchecked")
                @Override
                public <V> Registry.BackingStore<V> getStore(Registry<V> registry) {
                    return (Registry.BackingStore<V>) stores.computeIfAbsent(
                            registry.getRegistryId(), id -> new Store<>());
                }
            });
        } catch (IllegalStateException alreadyInstalled) {
            /* Another test class in this JVM got there first; its store is fine. */
        }

        /*
         * Chunks store block-state ids, so the state table must exist before one can
         * be constructed. The engine builds it once after the loader freezes the
         * registries; a unit test has to stand in for that.
         */
        if (!BlockStates.isBuilt()) {
            BlockStates.build(BlockRegistry.getAll());
        }
    }

    private static final class Store<V> implements Registry.BackingStore<V> {
        private final Map<Identifier, V> byKey = new LinkedHashMap<>();
        private final Map<V, Identifier> byValue = new IdentityHashMap<>();

        @Override public void put(Identifier id, V value) { byKey.put(id, value); byValue.put(value, id); }
        @Override public V get(Identifier id) { return byKey.get(id); }
        @Override public Optional<Identifier> getKey(V v) { return Optional.ofNullable(byValue.get(v)); }
        @Override public Collection<V> values() { return byKey.values(); }
        @Override public Set<Identifier> keySet() { return byKey.keySet(); }
        @Override public int size() { return byKey.size(); }
        @Override public boolean isFrozen() { return false; }
    }

    private static short stone() { return BlockRegistry.STONE.getNumericId(); }
    private static short air()   { return BlockRegistry.AIR.getNumericId(); }

    // ===============================================================
    // Release semantics
    // ===============================================================

    @Test
    void chunkStartsUnreleased() {
        assertFalse(new Chunk(0, 0, 0).isReleased());
    }

    @Test
    void releaseMarksTheChunkAndDropsNeighbours() {
        Chunk chunk = new Chunk(0, 0, 0);
        Chunk north = new Chunk(0, 0, -1);
        chunk.setNeighbor(Chunk.ChunkDirection.NORTH, north);
        assertEquals(north, chunk.neighbor(Chunk.ChunkDirection.NORTH));

        chunk.release();

        assertTrue(chunk.isReleased());
        assertNull(chunk.neighbor(Chunk.ChunkDirection.NORTH),
                "neighbour references must be dropped so adjacent chunks do not pin this one");
    }

    @Test
    void writingAfterReleaseDoesNotThrow() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.release();

        /*
         * This is the exact call that used to throw: a generator thread writing
         * terrain into a chunk the streaming pass had already unloaded.
         */
        chunk.setBlock(3, 4, 5, stone());

        assertEquals(stone(), chunk.getBlock(3, 4, 5),
                "storage must survive release, or a write lands nowhere and terrain is lost");
    }

    @Test
    void readingAfterReleaseDoesNotThrow() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(1, 2, 3, stone());
        chunk.release();

        /* The mesher's read path, against a chunk unloaded mid-mesh. */
        assertEquals(stone(), chunk.getBlock(1, 2, 3));
        assertEquals(air(), chunk.getBlock(9, 9, 9));
    }

    @Test
    void releaseIsIdempotent() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.release();
        chunk.release();

        assertTrue(chunk.isReleased());
        chunk.setBlock(0, 0, 0, stone());
        assertEquals(stone(), chunk.getBlock(0, 0, 0));
    }

    // ===============================================================
    // The original race
    // ===============================================================

    @Test
    void concurrentReleaseDuringGenerationNeverThrows() throws Exception {
        /*
         * Reproduces the reported crash directly: one thread fills a chunk the way
         * ChunkGenerator.generateTerrain does while another releases it the way the
         * streaming pass does. Before the fix this threw a NullPointerException
         * within the first few iterations.
         */
        final int iterations = 300;
        AtomicReference<Throwable> writerFailure = new AtomicReference<>();

        for (int i = 0; i < iterations; i++) {
            Chunk chunk = new Chunk(i, 0, 0);
            CountDownLatch start = new CountDownLatch(1);

            Thread writer = new Thread(() -> {
                try {
                    start.await();
                    for (int x = 0; x < Chunk.SIZE; x++) {
                        for (int y = 0; y < Chunk.SIZE; y++) {
                            for (int z = 0; z < Chunk.SIZE; z++) {
                                chunk.setBlock(x, y, z, stone());
                            }
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    writerFailure.compareAndSet(null, t);
                }
            }, "test-generator");

            Thread releaser = new Thread(() -> {
                try {
                    start.await();
                    chunk.release();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "test-streaming");

            writer.start();
            releaser.start();
            start.countDown();

            writer.join(TimeUnit.SECONDS.toMillis(5));
            releaser.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(writer.isAlive(), "writer thread hung on iteration " + i);
            assertFalse(releaser.isAlive(), "releaser thread hung on iteration " + i);

            if (writerFailure.get() != null) {
                throw new AssertionError(
                        "writing to a chunk released concurrently threw on iteration " + i,
                        writerFailure.get());
            }
        }
    }

    @Test
    void concurrentReleaseDuringMeshReadNeverThrows() throws Exception {
        final int iterations = 300;
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();

        for (int i = 0; i < iterations; i++) {
            Chunk chunk = new Chunk(i, 1, 0);
            chunk.setBlock(0, 0, 0, stone());
            CountDownLatch start = new CountDownLatch(1);

            Thread reader = new Thread(() -> {
                try {
                    start.await();
                    long seen = 0;
                    for (int x = 0; x < Chunk.SIZE; x++) {
                        for (int y = 0; y < Chunk.SIZE; y++) {
                            for (int z = 0; z < Chunk.SIZE; z++) {
                                seen += chunk.getBlock(x, y, z);
                            }
                        }
                    }
                    if (seen < 0) throw new IllegalStateException("unreachable");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Throwable t) {
                    readerFailure.compareAndSet(null, t);
                }
            }, "test-mesher");

            Thread releaser = new Thread(() -> {
                try {
                    start.await();
                    chunk.release();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "test-streaming");

            reader.start();
            releaser.start();
            start.countDown();

            reader.join(TimeUnit.SECONDS.toMillis(5));
            releaser.join(TimeUnit.SECONDS.toMillis(5));
            assertFalse(reader.isAlive(), "reader thread hung on iteration " + i);
            assertFalse(releaser.isAlive(), "releaser thread hung on iteration " + i);

            if (readerFailure.get() != null) {
                throw new AssertionError(
                        "reading a chunk released concurrently threw on iteration " + i,
                        readerFailure.get());
            }
        }
    }
}
