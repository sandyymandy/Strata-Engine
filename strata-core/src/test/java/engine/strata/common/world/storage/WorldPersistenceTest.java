package engine.strata.common.world.storage;

import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.RegistryRemap;
import engine.strata.api.registry.RegistrySnapshot;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.BlockStates;
import engine.strata.common.world.block.PlaceholderStates;
import engine.strata.common.world.block.Properties;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.ChunkSnapshot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// WorldPersistenceTest
// ===============================================================

/**
 * Covers the save path end to end: capturing a chunk, encoding it, writing it
 * through a region file, and reading it back into a fresh chunk with every voxel
 * intact.
 *
 * <p>Also pins the two rules that decide <em>which</em> chunks reach disk at all.
 * Generation writes through {@code Chunk.setBlock} and must leave a chunk clean,
 * because generated terrain is reproducible from the seed for free; gameplay writes
 * go through {@code ChunkManager} and must mark it dirty. Getting that backwards
 * either saves the whole explored world or silently loses every edit, and neither
 * failure shows up in a round-trip test.
 */
final class WorldPersistenceTest {

    @TempDir
    Path saveDirectory;

    @BeforeAll
    static void installRegistryAndStates() {
        TestRegistries.install();
    }

    private static RegistryRemap identityRemap() {
        RegistrySnapshot live = BlockStates.snapshot();
        return live.remapTo(live, (id, offset, span) -> {
            throw new AssertionError("nothing should be unknown against the live snapshot");
        });
    }

    /** Fills a chunk with a deterministic mix of blocks, as generation would. */
    private static void fillVaried(Chunk chunk, long seed) {
        short[] palette = {
                BlockRegistry.AIR.getNumericId(),
                BlockRegistry.STONE.getNumericId(),
                BlockRegistry.DIRT.getNumericId(),
                BlockRegistry.GRASS.getNumericId(),
                BlockRegistry.STONE_BRICK.getNumericId(),
        };
        Random random = new Random(seed);
        for (int y = 0; y < Chunk.SIZE; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    chunk.setBlock(x, y, z, palette[random.nextInt(palette.length)]);
                }
            }
        }
    }

    private static void assertSameVoxels(Chunk expected, Chunk actual) {
        for (int y = 0; y < Chunk.SIZE; y++) {
            for (int z = 0; z < Chunk.SIZE; z++) {
                for (int x = 0; x < Chunk.SIZE; x++) {
                    assertSame(expected.getState(x, y, z), actual.getState(x, y, z),
                            "voxel [" + x + ", " + y + ", " + z + "] differs");
                }
            }
        }
    }

    // ===============================================================
    // Codec
    // ===============================================================

    @Test
    void aVariedChunkSurvivesEncodingAndDecoding() {
        Chunk original = new Chunk(3, -2, 7);
        fillVaried(original, 1234);

        ChunkSnapshot captured = original.capture();
        assertFalse(captured.isUniform());

        byte[] payload = ChunkCodec.encode(captured);
        ChunkSnapshot decoded = ChunkCodec.decode(3, -2, 7, payload, identityRemap());

        Chunk restored = new Chunk(3, -2, 7);
        restored.restore(decoded);

        assertSameVoxels(original, restored);
        assertEquals(original.getPaletteSize(), restored.getPaletteSize());
        assertEquals(original.getBitsPerVoxel(), restored.getBitsPerVoxel());
    }

    @Test
    void propertyValuesSurviveTheRoundTrip() {
        Chunk original = new Chunk(0, 0, 0);

        /*
         * State, not just block id: a conveyor turned away from its default facing
         * must come back turned. This is what a palette of state ids buys, and what
         * a save format keyed on block ids alone would silently discard.
         */
        BlockState placed = BlockRegistry.CONVEYOR.getDefaultState();
        BlockState rotated = placed.cycle(Properties.HORIZONTAL_FACING);
        assertNotSame(placed, rotated, "the conveyor must actually have turned");

        original.setState(1, 2, 3, rotated);
        original.setBlock(4, 5, 6, BlockRegistry.STONE.getNumericId());

        ChunkSnapshot decoded = ChunkCodec.decode(0, 0, 0,
                ChunkCodec.encode(original.capture()), identityRemap());

        Chunk restored = new Chunk(0, 0, 0);
        restored.restore(decoded);

        assertSame(rotated, restored.getState(1, 2, 3));
        assertSame(BlockRegistry.STONE.getDefaultState(), restored.getState(4, 5, 6));
    }

    @Test
    void aUniformChunkCarriesNoPayloadAtAll() {
        Chunk airChunk = new Chunk(0, 40, 0);
        ChunkSnapshot captured = airChunk.capture();

        assertTrue(captured.isUniform(), "an untouched chunk is all air");
        assertEquals(BlockStates.defaultStateIdOf(BlockRegistry.AIR.getNumericId()),
                captured.uniformStateId());
    }

    @Test
    void aTruncatedPayloadIsRefusedRatherThanMisread() {
        Chunk chunk = new Chunk(0, 0, 0);
        fillVaried(chunk, 99);
        byte[] payload = ChunkCodec.encode(chunk.capture());

        byte[] truncated = new byte[payload.length / 2];
        System.arraycopy(payload, 0, truncated, 0, truncated.length);

        RegistryRemap remap = identityRemap();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> ChunkCodec.decode(0, 0, 0, truncated, remap));
    }

    // ===============================================================
    // Dirty Tracking
    // ===============================================================

    @Test
    void generationLeavesAChunkCleanButAGameplayWriteDoesNot() {
        ChunkManager manager = new ChunkManager();
        Chunk chunk = manager.getOrCreateChunk(0, 0, 0);

        /*
         * World generation writes straight to Chunk.setBlock, bypassing the manager
         * entirely, so terrain it produces stays clean and costs no disk: it can be
         * regenerated from the seed at any time.
         */
        chunk.setBlock(1, 1, 1, BlockRegistry.STONE.getNumericId());
        assertFalse(chunk.isDirty(), "generated terrain must not be marked for saving");

        // A gameplay edit goes through the manager, which is the funnel that marks it.
        manager.setBlock(2, 2, 2, BlockRegistry.DIRT.getNumericId());
        assertTrue(chunk.isDirty(), "a player edit must be marked for saving");
    }

    @Test
    void aStateWriteMarksTheChunkForSavingToo() {
        ChunkManager manager = new ChunkManager();
        Chunk chunk = manager.getOrCreateChunk(0, 0, 0);
        assertFalse(chunk.isDirty());

        manager.setState(3, 3, 3, BlockRegistry.STONE.getDefaultState());
        assertTrue(chunk.isDirty());
    }

    // ===============================================================
    // Storage
    // ===============================================================

    @Test
    void anEditedChunkComesBackAfterTheWorldIsClosedAndReopened() {
        Chunk original = new Chunk(2, 1, -5);
        fillVaried(original, 555);

        WorldData defaults = WorldData.create("test", 8675309L, 0, 90, 0);

        WorldStorage storage = WorldStorage.open(saveDirectory, defaults);
        try {
            storage.save(original.capture());
            storage.flush();
        } finally {
            storage.close();
        }

        WorldStorage reopened = WorldStorage.open(saveDirectory, defaults);
        try {
            ChunkSnapshot stored = reopened.load(2, 1, -5);
            assertNotNull(stored, "the chunk must be found on disk");
            Chunk restored = new Chunk(2, 1, -5);
            restored.restore(stored);
            assertSameVoxels(original, restored);
        } finally {
            reopened.close();
        }
    }

    @Test
    void anUnsavedChunkReportsAbsentSoItCanBeGenerated() {
        WorldStorage storage = WorldStorage.open(saveDirectory,
                WorldData.create("test", 1L, 0, 90, 0));
        try {
            assertNull(storage.load(1000, 1000, 1000));
        } finally {
            storage.close();
        }
    }

    @Test
    void loadingAnUnsavedChunkCreatesNoRegionFile() {
        WorldStorage storage = WorldStorage.open(saveDirectory,
                WorldData.create("test", 1L, 0, 90, 0));
        try {
            storage.load(500, 500, 500);
        } finally {
            storage.close();
        }

        Path regionDirectory = saveDirectory.resolve("region");
        try (var entries = Files.list(regionDirectory)) {
            assertEquals(0, entries.count(),
                    "a read miss must not litter the save with empty region files");
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void aChunkEmptiedByThePlayerStaysEmptiedRatherThanRegenerating() {
        /*
         * An all-air chunk saved deliberately is not the same as one that was never
         * saved. The uniform flag must survive so a hollowed-out chunk loads back
         * empty instead of the generator refilling it with terrain.
         */
        Chunk hollowed = new Chunk(0, 1, 0);
        WorldData defaults = WorldData.create("test", 4L, 0, 90, 0);

        WorldStorage storage = WorldStorage.open(saveDirectory, defaults);
        try {
            storage.save(hollowed.capture());
            storage.flush();

            ChunkSnapshot stored = storage.load(0, 1, 0);
            assertNotNull(stored);
            Chunk restored = new Chunk(0, 1, 0);
            restored.restore(stored);
            assertTrue(restored.isEmpty());
        } finally {
            storage.close();
        }
    }

    @Test
    void theStoredSeedWinsOverARequestedOne() {
        WorldStorage created = WorldStorage.open(saveDirectory,
                WorldData.create("test", 111L, 1, 2, 3));
        created.close();

        WorldStorage reopened = WorldStorage.open(saveDirectory,
                WorldData.create("test", 999L, 0, 0, 0));
        try {
            assertEquals(111L, reopened.worldData().seed(),
                    "regenerated terrain must match what was saved beside it");
            assertEquals(1, reopened.worldData().spawnX());
        } finally {
            reopened.close();
        }
    }

    @Test
    void aWorldWritesItsRegistrySnapshotBesideItsRegions() {
        WorldStorage storage = WorldStorage.open(saveDirectory,
                WorldData.create("test", 1L, 0, 90, 0));
        try {
            Path snapshotPath = saveDirectory.resolve("registry.strdat");
            assertTrue(Files.exists(snapshotPath),
                    "no id may reach disk without the snapshot that explains it");

            RegistrySnapshot stored = RegistrySnapshot.decode(Files.readAllBytes(snapshotPath));
            assertEquals(BlockStates.snapshot(), stored);
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        } finally {
            storage.close();
        }
    }

    // ===============================================================
    // Placeholders
    // ===============================================================

    @Test
    void aWorldSavedWithAMissingAddonKeepsTheBlocksItPlaced() {
        PlaceholderStates.clear();
        try {
            RegistrySnapshot live = BlockStates.snapshot();

            /* A snapshot as if an addon had been installed ahead of every core block. */
            RegistrySnapshot.Builder withAddon =
                    RegistrySnapshot.builder(BlockStates.SNAPSHOT_ID);
            withAddon.add(Identifier.of("myaddon:copper"), 3);
            for (RegistrySnapshot.Entry entry : live.entries()) {
                withAddon.add(entry.id(), entry.span() );
            }
            RegistrySnapshot saved = withAddon.build();

            RegistryRemap remap = saved.remapTo(live, PlaceholderStates::idFor);

            assertEquals(1, remap.unknownRuns());
            assertEquals(1, PlaceholderStates.count());

            /* The addon's three states became three distinct reserved ids, not air. */
            int first = remap.map(0);
            int second = remap.map(1);
            int third = remap.map(2);
            assertTrue(PlaceholderStates.isPlaceholder(first));
            assertNotEquals(first, second);
            assertNotEquals(second, third);
            assertEquals(Identifier.of("myaddon:copper"),
                    PlaceholderStates.describe(second).id());

            /* Core blocks shifted by three and must all still resolve correctly. */
            assertEquals(0, remap.map(3));

            /*
             * And the snapshot written back out names the missing addon again, so the
             * ids in the region files beside it stay meaningful and reinstalling the
             * addon restores those blocks exactly.
             */
            RegistrySnapshot rewritten = PlaceholderStates.extend(live);
            assertEquals(live.idBound() + 3, rewritten.idBound());
            assertEquals(3, rewritten.entry(Identifier.of("myaddon:copper")).span());
        } finally {
            PlaceholderStates.clear();
        }
    }
}
