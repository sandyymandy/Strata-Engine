package engine.strata.common.world.chunk;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.Registry;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.BlockStates;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ChunkStorageTest
// ===============================================================

/**
 * Covers the palettised chunk storage that replaced the per-layer block-id arrays
 * and the parallel opaque state array.
 *
 * <p>The memory assertions are the point of the change and are written as hard
 * bounds rather than observations, so a future regression that reintroduces a
 * full-width per-voxel array fails here instead of quietly costing an order of
 * magnitude.
 */
final class ChunkStorageTest {

    /** What the previous {@code short[]} + {@code int[VOLUME]} pair could reach. */
    private static final int PREVIOUS_WORST_CASE_BYTES = 192 * 1024;

    @BeforeAll
    static void installRegistryAndStates() {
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
            /* Another test class in this JVM installed one; it serves just as well. */
        }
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
    private static short dirt()  { return BlockRegistry.DIRT.getNumericId(); }
    private static short grass() { return BlockRegistry.GRASS.getNumericId(); }
    private static short air()   { return BlockRegistry.AIR.getNumericId(); }

    // ===============================================================
    // Block round-trip
    // ===============================================================

    @Test
    void aFreshChunkIsAllAirAndEmpty() {
        Chunk chunk = new Chunk(0, 0, 0);

        assertTrue(chunk.isEmpty());
        assertTrue(chunk.isUniform());
        assertEquals(air(), chunk.getUniformBlockId());
        assertEquals(air(), chunk.getBlock(0, 0, 0));
        assertEquals(air(), chunk.getBlock(31, 31, 31));
    }

    @Test
    void everyVoxelRoundTripsIndependently() {
        Chunk chunk = new Chunk(0, 0, 0);
        Random random = new Random(42);
        short[] blocks = {air(), stone(), dirt(), grass()};
        short[][][] expected = new short[Chunk.SIZE][Chunk.SIZE][Chunk.SIZE];

        for (int x = 0; x < Chunk.SIZE; x++) {
            for (int y = 0; y < Chunk.SIZE; y++) {
                for (int z = 0; z < Chunk.SIZE; z++) {
                    expected[x][y][z] = blocks[random.nextInt(blocks.length)];
                    chunk.setBlock(x, y, z, expected[x][y][z]);
                }
            }
        }

        for (int x = 0; x < Chunk.SIZE; x++) {
            for (int y = 0; y < Chunk.SIZE; y++) {
                for (int z = 0; z < Chunk.SIZE; z++) {
                    assertEquals(expected[x][y][z], chunk.getBlock(x, y, z),
                            "voxel (" + x + "," + y + "," + z + ") did not round-trip");
                }
            }
        }
    }

    @Test
    void writingOneVoxelLeavesEveryOtherUntouched() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(16, 16, 16, stone());

        assertEquals(stone(), chunk.getBlock(16, 16, 16));
        assertEquals(air(), chunk.getBlock(15, 16, 16));
        assertEquals(air(), chunk.getBlock(17, 16, 16));
        assertEquals(air(), chunk.getBlock(16, 15, 16));
        assertEquals(air(), chunk.getBlock(16, 16, 15));
    }

    @Test
    void outOfBoundsReadsReturnAirAndWritesAreIgnored() {
        Chunk chunk = new Chunk(0, 0, 0);

        assertEquals(air(), chunk.getBlock(-1, 0, 0));
        assertEquals(air(), chunk.getBlock(0, 32, 0));

        chunk.setBlock(-1, 0, 0, stone());
        chunk.setBlock(0, 0, 32, stone());
        assertTrue(chunk.isEmpty(), "an out-of-bounds write must not disturb the chunk");
    }

    @Test
    void fillWritesTheWholeRegion() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.fill(0, 0, 0, 31, 15, 31, stone());

        assertEquals(stone(), chunk.getBlock(0, 0, 0));
        assertEquals(stone(), chunk.getBlock(31, 15, 31));
        assertEquals(air(), chunk.getBlock(0, 16, 0), "the region above must stay air");
        assertFalse(chunk.isEmpty());
    }

    // ===============================================================
    // State round-trip
    // ===============================================================

    @Test
    void statesRoundTripAndAgreeWithTheBlockView() {
        Chunk chunk = new Chunk(0, 0, 0);
        BlockState stoneState = BlockRegistry.STONE.getDefaultState();

        chunk.setState(2, 3, 4, stoneState);

        assertSame(stoneState, chunk.getState(2, 3, 4),
                "states are shared instances, so the same object must come back");
        assertEquals(stone(), chunk.getBlock(2, 3, 4),
                "the block view must agree with the state view");
    }

    @Test
    void settingABlockStoresItsDefaultState() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(1, 1, 1, grass());

        assertSame(BlockRegistry.GRASS.getDefaultState(), chunk.getState(1, 1, 1),
                "setBlock means this block in its default state");
    }

    @Test
    void outOfBoundsStateReadsReturnAirsDefault() {
        Chunk chunk = new Chunk(0, 0, 0);
        assertSame(BlockRegistry.AIR.getDefaultState(), chunk.getState(-5, 0, 0));
    }

    // ===============================================================
    // Emptiness and uniformity
    // ===============================================================

    @Test
    void oneSolidVoxelMakesTheChunkNonEmpty() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(5, 5, 5, stone());

        assertFalse(chunk.isEmpty());
        assertFalse(chunk.isUniform());
    }

    @Test
    void fillingEntirelyWithOneBlockIsUniformButNotEmpty() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.fill(0, 0, 0, 31, 31, 31, stone());
        chunk.tryCompact();

        assertTrue(chunk.isUniform());
        assertEquals(stone(), chunk.getUniformBlockId());
        assertFalse(chunk.isEmpty());
    }

    @Test
    void compactingReclaimsTheVoxelArrayWhenVarietyIsGone() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(0, 0, 0, stone());
        int variedCost = chunk.getMemoryUsage();
        assertTrue(chunk.getBitsPerVoxel() > 0);

        chunk.setBlock(0, 0, 0, air());
        assertTrue(chunk.tryCompact(), "the chunk is all air again and must collapse");

        assertTrue(chunk.isUniform());
        assertTrue(chunk.isEmpty(), "collapsing back to air must restore emptiness");
        assertTrue(chunk.getMemoryUsage() < variedCost,
                "collapsing must release the voxel array");
    }

    @Test
    void compactingRefusesWhileTheChunkIsStillVaried() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(0, 0, 0, stone());
        assertFalse(chunk.tryCompact());
        assertFalse(chunk.isUniform());
    }

    // ===============================================================
    // Memory
    // ===============================================================

    @Test
    void anAirChunkAllocatesNoVoxelArray() {
        Chunk chunk = new Chunk(0, 0, 0);

        assertEquals(0, chunk.getBitsPerVoxel());
        assertTrue(chunk.getMemoryUsage() < 64,
                "the sky is mostly air; an empty chunk must cost effectively nothing, got "
                        + chunk.getMemoryUsage() + " bytes");
    }

    @Test
    void aSolidStoneChunkAllocatesNoVoxelArray() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.fill(0, 0, 0, 31, 31, 31, stone());
        chunk.tryCompact();

        assertTrue(chunk.getMemoryUsage() < 64,
                "solid stone is one value and must collapse to uniform, got "
                        + chunk.getMemoryUsage() + " bytes");
    }

    @Test
    void aRealisticTerrainChunkCostsAboutEightKilobytes() {
        Chunk chunk = new Chunk(0, 0, 0);

        /* Stone below, dirt, grass on top, air above — an ordinary surface chunk. */
        for (int x = 0; x < Chunk.SIZE; x++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                int surface = 12 + ((x + z) % 5);
                for (int y = 0; y < surface - 3; y++)      chunk.setBlock(x, y, z, stone());
                for (int y = surface - 3; y < surface; y++) chunk.setBlock(x, y, z, dirt());
                chunk.setBlock(x, surface, z, grass());
            }
        }

        int bytes = chunk.getMemoryUsage();
        assertEquals(2, chunk.getBitsPerVoxel(),
                "four palette entries index in two bits, not four");
        assertTrue(bytes <= 9 * 1024,
                "a four-state terrain chunk must fit in ~8 KiB, got " + bytes + " bytes");
        assertTrue(bytes * 20 < PREVIOUS_WORST_CASE_BYTES,
                "this must be at least twenty times cheaper than the previous layout, got "
                        + bytes + " vs " + PREVIOUS_WORST_CASE_BYTES);
    }

    @Test
    void evenAPathologicallyVariedChunkBeatsTheOldLayout() {
        Chunk chunk = new Chunk(0, 0, 0);
        Random random = new Random(7);
        int blockCount = BlockRegistry.getAll().size();

        for (int i = 0; i < Chunk.VOLUME; i++) {
            int x = i % Chunk.SIZE;
            int y = (i / Chunk.SIZE) % Chunk.SIZE;
            int z = i / Chunk.AREA;
            chunk.setBlock(x, y, z, (short) random.nextInt(blockCount));
        }

        assertTrue(chunk.getMemoryUsage() < PREVIOUS_WORST_CASE_BYTES / 2,
                "even every block type at once must beat the old worst case, got "
                        + chunk.getMemoryUsage() + " bytes");
    }
}
