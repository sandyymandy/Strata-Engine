package engine.strata.common.world.storage;

import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;
import engine.strata.api.registry.RegistryRemap;
import engine.strata.api.registry.RegistrySnapshot;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.common.world.block.BlockStates;
import engine.strata.common.world.block.data.BlockDataChannel;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkSnapshot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ChunkSectionPersistenceTest
// ===============================================================

/**
 * Covers everything a chunk stores beyond its voxels: addon data attached to the
 * chunk, the per-block data channels, and the section tail that carries both.
 *
 * <p>The extensibility of that tail is the property worth pinning. A section a
 * build does not recognise must be stepped over rather than treated as an error, or
 * a world written by a build with more sections could never be opened by one with
 * fewer.
 */
final class ChunkSectionPersistenceTest {

    private static final Identifier INVENTORY = Identifier.of("strata:inventory");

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

    // ===============================================================
    // Codec
    // ===============================================================

    @Test
    void chunkDataAndBlockChannelsSurviveThePayloadRoundTrip() {
        Chunk chunk = new Chunk(1, 2, 3);
        chunk.setBlock(0, 0, 0, BlockRegistry.STONE.getNumericId());

        chunk.persistentData().putString("myaddon:claim", "ana").putInt("myaddon:level", 4);
        chunk.blockData().getOrCreate(INVENTORY)
                .getOrCreate(BlockDataChannel.pack(5, 6, 7))
                .putString("item", "strata:coal")
                .putInt("count", 32);

        ChunkSnapshot decoded = ChunkCodec.decode(1, 2, 3,
                ChunkCodec.encode(chunk.capture()), identityRemap());

        Chunk restored = new Chunk(1, 2, 3);
        restored.restore(decoded);

        assertEquals("ana", restored.persistentData().getString("myaddon:claim"));
        assertEquals(4, restored.persistentData().getInt("myaddon:level"));

        DataContainer row = restored.peekBlockData()
                .get(INVENTORY, BlockDataChannel.pack(5, 6, 7));
        assertNotNull(row);
        assertEquals("strata:coal", row.getString("item"));
        assertEquals(32, row.getInt("count"));
    }

    @Test
    void aChunkWithNothingExtraWritesNoSections() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.setBlock(1, 1, 1, BlockRegistry.STONE.getNumericId());

        ChunkSnapshot captured = chunk.capture();
        assertFalse(captured.hasExtras());

        ChunkSnapshot decoded = ChunkCodec.decode(0, 0, 0,
                ChunkCodec.encode(captured), identityRemap());

        assertNull(decoded.persistentData());
        assertNull(decoded.blockData());
    }

    @Test
    void aUniformChunkCarryingDataStillStoresItsVoxelsForFree() {
        /*
         * An all-air chunk with a claim on it has no voxel information worth storing
         * but does have a section. It must not fall back to writing a full index
         * array to have somewhere to put it.
         */
        Chunk airChunk = new Chunk(0, 40, 0);
        airChunk.persistentData().putString("myaddon:claim", "bo");

        ChunkSnapshot captured = airChunk.capture();
        assertTrue(captured.isUniform());
        assertTrue(captured.hasExtras());

        byte[] payload = ChunkCodec.encode(captured);
        assertTrue(payload.length < 200,
                "a uniform chunk with one small section encoded to " + payload.length + " bytes");

        Chunk restored = new Chunk(0, 40, 0);
        restored.restore(ChunkCodec.decode(0, 40, 0, payload, identityRemap()));

        assertTrue(restored.isUniform());
        assertTrue(restored.isEmpty());
        assertEquals("bo", restored.persistentData().getString("myaddon:claim"));
    }

    // ===============================================================
    // Dirty Tracking
    // ===============================================================

    @Test
    void askingForChunkDataMarksTheChunkForSaving() {
        Chunk chunk = new Chunk(0, 0, 0);
        assertFalse(chunk.isDirty());

        chunk.persistentData();

        assertTrue(chunk.isDirty(),
                "a container handed out cannot report back when it is written to");
    }

    @Test
    void testingForChunkDataDoesNotMarkTheChunk() {
        Chunk chunk = new Chunk(0, 0, 0);

        assertFalse(chunk.hasPersistentData());
        assertFalse(chunk.hasBlockData());
        assertNull(chunk.peekBlockData());

        assertFalse(chunk.isDirty(), "the read path must be free of side effects");
    }

    @Test
    void aRestoredChunkIsCleanBecauseItMatchesWhatIsOnDisk() {
        Chunk chunk = new Chunk(0, 0, 0);
        chunk.persistentData().putInt("x", 1);

        Chunk restored = new Chunk(0, 0, 0);
        restored.restore(ChunkCodec.decode(0, 0, 0,
                ChunkCodec.encode(chunk.capture()), identityRemap()));

        assertFalse(restored.isDirty());
    }

    // ===============================================================
    // Through Storage
    // ===============================================================

    @Test
    void chunkDataReachesDiskAndComesBack() {
        Chunk chunk = new Chunk(6, -1, 2);
        chunk.setBlock(3, 3, 3, BlockRegistry.DIRT.getNumericId());
        chunk.persistentData().putLong("myaddon:visited", 99L);
        chunk.blockData().getOrCreate(INVENTORY)
                .getOrCreate(BlockDataChannel.pack(1, 2, 3))
                .putInt("count", 12);

        WorldData defaults = WorldData.create("test", 5L, 0, 90, 0);

        WorldStorage storage = WorldStorage.open(saveDirectory, defaults);
        try {
            storage.save(chunk.capture());
            storage.flush();
        } finally {
            storage.close();
        }

        WorldStorage reopened = WorldStorage.open(saveDirectory, defaults);
        try {
            ChunkSnapshot stored = reopened.load(6, -1, 2);
            assertNotNull(stored);

            Chunk restored = new Chunk(6, -1, 2);
            restored.restore(stored);

            assertEquals(99L, restored.persistentData().getLong("myaddon:visited"));
            assertEquals(12, restored.peekBlockData()
                    .get(INVENTORY, BlockDataChannel.pack(1, 2, 3)).getInt("count"));
        } finally {
            reopened.close();
        }
    }

    // ===============================================================
    // World Data
    // ===============================================================

    @Test
    void worldDataReachesDiskAndComesBack() {
        WorldData created = WorldData.create("test", 11L, 0, 90, 0);
        created.data().putString("myaddon:phase", "night");

        WorldStorage storage = WorldStorage.open(saveDirectory, created);
        try {
            storage.writeWorldData(storage.worldData());
        } finally {
            storage.close();
        }

        WorldStorage reopened = WorldStorage.open(saveDirectory,
                WorldData.create("test", 0L, 0, 0, 0));
        try {
            assertEquals("night", reopened.worldData().data().getString("myaddon:phase"));
        } finally {
            reopened.close();
        }
    }

    @Test
    void aWorldFileFromBeforeTheDataContainerStillLoads() {
        /*
         * The migration seam doing real work. A version 1 file has no data container
         * at all; it must upgrade to an empty one rather than being refused, which is
         * exactly what a world that never carried any would hold.
         */
        byte[] version1 = legacyWorldFile("old", 4242L, 1.0, 2.0, 3.0);

        WorldData decoded = WorldData.decode(version1);

        assertEquals("old", decoded.worldName());
        assertEquals(4242L, decoded.seed());
        assertEquals(2.0, decoded.spawnY());
        assertTrue(decoded.data().isEmpty());

        /* And it is written back at the current version, losing nothing. */
        assertEquals(decoded, WorldData.decode(decoded.encode()));
    }

    /** Builds a {@code world.strdat} in the version 1 layout, which had no data container. */
    private static byte[] legacyWorldFile(String name, long seed, double x, double y, double z) {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(bytes)) {
            out.writeInt(0x53545257);
            out.writeInt(1);
            out.writeUTF(name);
            out.writeLong(seed);
            out.writeDouble(x);
            out.writeDouble(y);
            out.writeDouble(z);
            out.writeLong(1000L);
            out.writeLong(2000L);
            out.writeUTF("dev");
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        return bytes.toByteArray();
    }
}
