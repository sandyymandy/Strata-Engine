package engine.strata.common.world.block.data;

import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlockDataChannelTest
// ===============================================================

/**
 * Covers the columnar per-block data store.
 *
 * <p>The sorted-keys invariant carries most of the weight: lookup is a binary
 * search, so a channel whose positions stopped ascending would not fail loudly, it
 * would quietly start missing entries. Every mutation path is checked to leave the
 * order intact, and decoding refuses data that does not.
 */
final class BlockDataChannelTest {

    private static final Identifier INVENTORY = Identifier.of("strata:inventory");

    private static DataContainer row(int value) {
        return DataContainer.create().putInt("v", value);
    }

    // ===============================================================
    // Position Packing
    // ===============================================================

    @Test
    void positionsPackAndUnpackAcrossTheWholeChunk() {
        for (int x = 0; x < 32; x += 7) {
            for (int y = 0; y < 32; y += 5) {
                for (int z = 0; z < 32; z += 3) {
                    int packed = BlockDataChannel.pack(x, y, z);
                    assertEquals(x, BlockDataChannel.unpackX(packed));
                    assertEquals(y, BlockDataChannel.unpackY(packed));
                    assertEquals(z, BlockDataChannel.unpackZ(packed));
                }
            }
        }
    }

    @Test
    void aPositionOutsideTheChunkIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> BlockDataChannel.pack(32, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> BlockDataChannel.pack(0, -1, 0));
    }

    @Test
    void everyPositionInAChunkPacksUniquely() {
        boolean[] seen = new boolean[1 << 15];
        for (int x = 0; x < 32; x++) {
            for (int y = 0; y < 32; y++) {
                for (int z = 0; z < 32; z++) {
                    int packed = BlockDataChannel.pack(x, y, z);
                    assertFalse(seen[packed], "two positions collided on " + packed);
                    seen[packed] = true;
                }
            }
        }
    }

    // ===============================================================
    // Storage
    // ===============================================================

    @Test
    void anEmptyChannelHoldsNothing() {
        BlockDataChannel channel = new BlockDataChannel();

        assertTrue(channel.isEmpty());
        assertEquals(0, channel.size());
        assertNull(channel.get(BlockDataChannel.pack(1, 2, 3)));
    }

    @Test
    void entriesStayInAscendingPositionOrderHoweverTheyArrive() {
        /*
         * Inserted deliberately out of order and at random, because ascending order
         * is what binary search depends on and an insert that appended would pass
         * every round-trip test while silently breaking lookup.
         */
        BlockDataChannel channel = new BlockDataChannel();
        Random random = new Random(1234);
        int[] positions = new int[200];
        for (int i = 0; i < positions.length; i++) {
            positions[i] = BlockDataChannel.pack(
                    random.nextInt(32), random.nextInt(32), random.nextInt(32));
            channel.put(positions[i], row(i));
        }

        for (int i = 1; i < channel.size(); i++) {
            assertTrue(channel.positionAt(i) > channel.positionAt(i - 1),
                    "positions are not ascending at slot " + i);
        }

        /* And every distinct position inserted is still findable. */
        for (int position : positions) {
            assertNotNull(channel.get(position), "lost the entry at " + position);
        }
    }

    @Test
    void writingTheSamePositionTwiceReplacesRatherThanDuplicates() {
        BlockDataChannel channel = new BlockDataChannel();
        int position = BlockDataChannel.pack(4, 5, 6);

        channel.put(position, row(1));
        channel.put(position, row(2));

        assertEquals(1, channel.size());
        assertEquals(2, channel.get(position).getInt("v"));
    }

    @Test
    void removingKeepsTheRemainingEntriesOrderedAndFindable() {
        BlockDataChannel channel = new BlockDataChannel();
        for (int i = 0; i < 20; i++) {
            channel.put(BlockDataChannel.pack(i, 0, 0), row(i));
        }

        for (int i = 0; i < 20; i += 2) {
            assertTrue(channel.remove(BlockDataChannel.pack(i, 0, 0)));
        }

        assertEquals(10, channel.size());
        for (int i = 1; i < 20; i += 2) {
            assertEquals(i, channel.get(BlockDataChannel.pack(i, 0, 0)).getInt("v"));
        }
        for (int i = 1; i < channel.size(); i++) {
            assertTrue(channel.positionAt(i) > channel.positionAt(i - 1));
        }
    }

    @Test
    void removingSomethingAbsentReportsSo() {
        BlockDataChannel channel = new BlockDataChannel();
        assertFalse(channel.remove(BlockDataChannel.pack(1, 1, 1)));
    }

    @Test
    void getOrCreateAllocatesOnceAndReturnsTheLiveRow() {
        BlockDataChannel channel = new BlockDataChannel();
        int position = BlockDataChannel.pack(7, 7, 7);

        channel.getOrCreate(position).putInt("count", 5);

        assertEquals(1, channel.size());
        assertEquals(5, channel.get(position).getInt("count"));
        assertEquals(5, channel.getOrCreate(position).getInt("count"));
        assertEquals(1, channel.size());
    }

    // ===============================================================
    // Serialisation
    // ===============================================================

    @Test
    void aChannelSurvivesTheRoundTrip() {
        BlockDataChannel channel = new BlockDataChannel();
        for (int i = 0; i < 30; i++) {
            channel.put(BlockDataChannel.pack(i % 32, i / 32, i % 5),
                    DataContainer.create().putInt("slot", i).putString("item", "strata:coal"));
        }

        BlockDataChannel restored = BlockDataChannel.CODEC.decode(
                DataContainer.decode(BlockDataChannel.CODEC.toContainer(channel).encode()));

        assertEquals(channel.size(), restored.size());
        for (int i = 0; i < channel.size(); i++) {
            assertEquals(channel.positionAt(i), restored.positionAt(i));
            assertEquals(channel.rowAt(i).getInt("slot"), restored.rowAt(i).getInt("slot"));
            assertEquals("strata:coal", restored.rowAt(i).getString("item"));
        }
    }

    @Test
    void anEmptyChannelRoundTrips() {
        BlockDataChannel restored = BlockDataChannel.CODEC.decode(
                BlockDataChannel.CODEC.toContainer(new BlockDataChannel()));
        assertTrue(restored.isEmpty());
    }

    @Test
    void encodingCopiesRowsRatherThanSharingThem() {
        /*
         * The snapshot is compressed on the save thread while gameplay keeps editing
         * the live rows. A shared reference would let a chest's contents change
         * halfway through being written.
         */
        BlockDataChannel channel = new BlockDataChannel();
        int position = BlockDataChannel.pack(1, 1, 1);
        channel.put(position, row(1));

        DataContainer encoded = BlockDataChannel.CODEC.toContainer(channel);
        channel.get(position).putInt("v", 99);

        assertEquals(1, BlockDataChannel.CODEC.decode(encoded).rowAt(0).getInt("v"));
    }

    @Test
    void aChannelWithUnorderedPositionsIsRefusedOnLoad() {
        DataContainer corrupt = DataContainer.create()
                .putColumns("pos", engine.strata.api.data.DataColumns.builder()
                        .ints("pos", new int[]{5, 3})
                        .build())
                .putList("rows", engine.strata.api.data.DataList.ofCompounds(row(1), row(2)));

        assertThrows(IllegalArgumentException.class, () -> BlockDataChannel.CODEC.decode(corrupt));
    }

    // ===============================================================
    // Channel Holder
    // ===============================================================

    @Test
    void channelsAreAllocatedOnFirstUseAndKeyedByIdentifier() {
        ChunkBlockData data = new ChunkBlockData();

        assertNull(data.get(INVENTORY));
        assertTrue(data.isEmpty());

        data.getOrCreate(INVENTORY).put(BlockDataChannel.pack(0, 0, 0), row(1));

        assertNotNull(data.get(INVENTORY));
        assertFalse(data.isEmpty());
        assertEquals(1, data.totalEntries());
    }

    @Test
    void breakingABlockClearsItsDataOnEveryChannel() {
        ChunkBlockData data = new ChunkBlockData();
        int position = BlockDataChannel.pack(2, 3, 4);
        data.getOrCreate(INVENTORY).put(position, row(1));
        data.getOrCreate(Identifier.of("strata:sign_text")).put(position, row(2));

        assertTrue(data.removeAt(position));

        assertEquals(0, data.totalEntries(),
                "data left behind would be inherited by whatever is placed next");
    }

    @Test
    void channelsSurviveTheRoundTripIncludingUnknownOnes() {
        ChunkBlockData data = new ChunkBlockData();
        data.getOrCreate(INVENTORY).put(BlockDataChannel.pack(1, 1, 1), row(7));
        data.getOrCreate(Identifier.of("myaddon:machine"))
                .put(BlockDataChannel.pack(2, 2, 2), row(8));

        ChunkBlockData restored = ChunkBlockData.CODEC.decode(
                DataContainer.decode(ChunkBlockData.CODEC.toContainer(data).encode()));

        assertEquals(2, restored.channelIds().size());
        assertEquals(7, restored.get(INVENTORY, BlockDataChannel.pack(1, 1, 1)).getInt("v"));
        assertEquals(8, restored.get(Identifier.of("myaddon:machine"),
                BlockDataChannel.pack(2, 2, 2)).getInt("v"),
                "a channel from an addon that is not installed must not be discarded");
    }

    @Test
    void emptyChannelsArePrunedRatherThanStored() {
        ChunkBlockData data = new ChunkBlockData();
        int position = BlockDataChannel.pack(0, 0, 0);
        data.getOrCreate(INVENTORY).put(position, row(1));
        data.removeAt(position);

        assertTrue(data.isEmpty());
        assertTrue(ChunkBlockData.CODEC.decode(
                ChunkBlockData.CODEC.toContainer(data)).channelIds().isEmpty());

        data.prune();
        assertTrue(data.channelIds().isEmpty());
    }

    // ===============================================================
    // The codec shape version
    // ===============================================================

    @Test
    void bothStoredShapesStampTheirVersion() {
        /*
         * The whole point of stamping at version 1, when nothing reads it yet: a decoder
         * that ignored the stamp cannot be taught to respect it once the data is written.
         */
        ChunkBlockData data = new ChunkBlockData();
        data.getOrCreate(INVENTORY).put(BlockDataChannel.pack(1, 1, 1), row(7));

        DataContainer encoded = ChunkBlockData.CODEC.toContainer(data);

        assertEquals(1, encoded.codecVersion(), "the channel map declares no shape version");
        assertEquals(1, encoded.getCompound(INVENTORY.toString()).codecVersion(),
                "a channel declares no shape version");
    }

    @Test
    void theVersionStampIsNotMistakenForAChannel() {
        /*
         * ChunkBlockData's keys are channel identifiers, so its container is the shape that
         * meets the reserved key head-on: Identifier.of("#v") throws, and counting it would
         * report a channel nobody added.
         */
        ChunkBlockData data = new ChunkBlockData();
        data.getOrCreate(INVENTORY).put(BlockDataChannel.pack(1, 1, 1), row(7));

        DataContainer encoded = ChunkBlockData.CODEC.toContainer(data);
        assertTrue(encoded.keys().stream().anyMatch(DataContainer::isReserved),
                "this test proves nothing unless a reserved key is actually present");

        ChunkBlockData restored = ChunkBlockData.CODEC.decode(encoded);
        assertEquals(1, restored.channelIds().size());
        assertEquals(7, restored.get(INVENTORY, BlockDataChannel.pack(1, 1, 1)).getInt("v"));
    }

    @Test
    void dataWrittenBeforeTheStampExistedReadsAsVersionZero() {
        /*
         * What a future migration has to handle. A channel saved before the stamp carries
         * no key at all, so codecVersion() answers zero rather than one — the same
         * allowance the authored formats make for a missing version field.
         */
        BlockDataChannel channel = new BlockDataChannel();
        channel.put(BlockDataChannel.pack(1, 1, 1), row(1));

        DataContainer unstamped = DataContainer.create();
        DataContainer stamped = BlockDataChannel.CODEC.toContainer(channel);
        for (String key : stamped.keys()) {
            if (!DataContainer.isReserved(key)) {
                unstamped.putCompound(key + "_placeholder", DataContainer.create());
            }
        }

        assertEquals(0, unstamped.codecVersion(),
                "a container with no stamp must report zero, not the current version");
    }

}
