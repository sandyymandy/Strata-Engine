package engine.strata.client.render.chunk;

import engine.strata.common.world.chunk.ChunkPos;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ChunkOcclusionStateTest
// ===============================================================

/**
 * Covers the table that took the occlusion flags off {@code Chunk}.
 *
 * <p>Nothing in the suite drives a GPU, so the render path this feeds cannot be
 * tested here. What can be, and is what the move actually put at risk, is the
 * bookkeeping: a streak that survives being interrupted would evict a chunk the
 * player is looking at, and an entry that outlives its chunk is a leak that grows
 * with every chunk the player walks past.
 */
final class ChunkOcclusionStateTest {

    private static final long KEY = ChunkPos.pack(4, -2, 17);

    // ===============================================================
    // Streaks
    // ===============================================================

    @Test
    void anUntouchedChunkIsNeitherHiddenNorTracked() {
        ChunkOcclusionState state = new ChunkOcclusionState();

        assertFalse(state.isHidden(KEY));
        assertEquals(0, state.trackedChunks(),
                "asking about a chunk must not start tracking it");
    }

    @Test
    void hiddenFramesAccumulate() {
        ChunkOcclusionState state = new ChunkOcclusionState();

        assertEquals(1, state.recordHidden(KEY));
        assertEquals(2, state.recordHidden(KEY));
        assertEquals(3, state.recordHidden(KEY));
    }

    @Test
    void oneVisibleFrameEndsTheStreak() {
        ChunkOcclusionState state = new ChunkOcclusionState();
        state.recordHidden(KEY);
        state.recordHidden(KEY);

        state.recordVisible(KEY);

        assertEquals(1, state.recordHidden(KEY),
                "a chunk seen even once must start counting again from scratch");
    }

    @Test
    void streaksAreKeptPerChunk() {
        ChunkOcclusionState state = new ChunkOcclusionState();
        long other = ChunkPos.pack(4, -2, 18);

        state.recordHidden(KEY);
        state.recordHidden(KEY);

        assertEquals(1, state.recordHidden(other));
    }

    // ===============================================================
    // Eviction
    // ===============================================================

    @Test
    void evictionIsWhatMakesTheMesherSkipAChunk() {
        ChunkOcclusionState state = new ChunkOcclusionState();

        state.recordHidden(KEY);
        assertFalse(state.isHidden(KEY),
                "counting hidden frames must not by itself skip the chunk");

        state.markEvicted(KEY);
        assertTrue(state.isHidden(KEY));

        state.clearEvicted(KEY);
        assertFalse(state.isHidden(KEY));
    }

    @Test
    void evictionRestartsTheStreak() {
        ChunkOcclusionState state = new ChunkOcclusionState();
        state.recordHidden(KEY);
        state.recordHidden(KEY);

        state.markEvicted(KEY);

        assertEquals(1, state.recordHidden(KEY));
    }

    // ===============================================================
    // Lifetime
    // ===============================================================

    @Test
    void entriesForUnloadedChunksAreDropped() {
        ChunkOcclusionState state = new ChunkOcclusionState();
        long unloaded = ChunkPos.pack(-9, 3, 0);
        state.markEvicted(KEY);
        state.markEvicted(unloaded);

        Set<Long> gone = new HashSet<>(Set.of(unloaded));
        state.forgetIf(gone::contains);

        assertEquals(1, state.trackedChunks());
        assertTrue(state.isHidden(KEY));
        assertFalse(state.isHidden(unloaded),
                "an evicted chunk has no mesh left to prune it by, so the table must "
                        + "drop it directly or the entry outlives the chunk");
    }

    // ===============================================================
    // Keys
    // ===============================================================

    @Test
    void negativeChunkCoordinatesSurvivePacking() {
        long key = ChunkPos.pack(-1, -1048575, 262143);

        assertEquals(-1, ChunkPos.unpackX(key));
        assertEquals(-1048575, ChunkPos.unpackY(key));
        assertEquals(262143, ChunkPos.unpackZ(key));
    }

    @Test
    void distinctPositionsGetDistinctKeys() {
        assertEquals(ChunkPos.pack(1, 2, 3), new ChunkPos(1, 2, 3).packed());
        assertFalse(ChunkPos.pack(1, 2, 3) == ChunkPos.pack(3, 2, 1));
        assertFalse(ChunkPos.pack(0, 0, -1) == ChunkPos.pack(0, -1, 0));
    }
}
