package engine.strata.api.registry;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// RegistrySnapshotTest
// ===============================================================

/**
 * Covers the id-stability guarantee: that a numeric id written against one
 * registry still means the same thing when read against another.
 *
 * <p>These assertions are the whole reason ids may reach disk at all. Every case
 * here is a way a real world gets corrupted &mdash; an addon reordered, an addon
 * removed, a block gaining a property &mdash; so each is written as a hard
 * expectation rather than an observation of current behaviour.
 */
final class RegistrySnapshotTest {

    private static final Identifier REGISTRY = Identifier.of("strata:block_states");

    /** Records every unknown identifier it is asked about, mapping each to a distinct id. */
    private static final class RecordingPolicy implements RegistrySnapshot.UnknownIdPolicy {

        final List<String> seen = new ArrayList<>();
        private final int base;

        RecordingPolicy(int base) {
            this.base = base;
        }

        @Override
        public int mapUnknown(Identifier id, int offset, int span) {
            seen.add(id + "@" + offset + "/" + span);
            return base + seen.size() - 1;
        }
    }

    private static RegistrySnapshot.UnknownIdPolicy rejecting() {
        return (id, offset, span) -> {
            throw new AssertionError("Did not expect '" + id + "' to be treated as unknown");
        };
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    @Test
    void snapshotSurvivesEncodingUnchanged() {
        RegistrySnapshot original = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .add(Identifier.of("strata:stone"), 1)
                .add(Identifier.of("strata:stair"), 4)
                .add(Identifier.of("myaddon:copper"), 2)
                .build();

        RegistrySnapshot decoded = RegistrySnapshot.decode(original.encode());

        assertEquals(original, decoded);
        assertEquals(REGISTRY, decoded.registryId());
        assertEquals(8, decoded.idBound());
        assertEquals(2, decoded.entry(Identifier.of("strata:stair")).firstId());
        assertEquals(4, decoded.entry(Identifier.of("strata:stair")).span());
    }

    @Test
    void decodingRejectsDataThatIsNotASnapshot() {
        assertThrows(IllegalArgumentException.class,
                () -> RegistrySnapshot.decode(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
    }

    @Test
    void decodingRejectsAFutureFormatVersion() {
        byte[] encoded = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:stone"), 1)
                .build()
                .encode();

        /* Bytes 4 to 7 are the format version, immediately after the magic. */
        encoded[7] = (byte) (RegistrySnapshot.FORMAT_VERSION + 1);

        assertThrows(IllegalArgumentException.class, () -> RegistrySnapshot.decode(encoded));
    }

    @Test
    void aSnapshotMustDescribeAContiguousIdSpace() {
        RegistrySnapshot.Builder builder = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:stone"), 1);

        assertThrows(IllegalArgumentException.class,
                () -> builder.add(Identifier.of("strata:dirt"), 5, 1));
    }

    // ===============================================================
    // Remapping
    // ===============================================================

    @Test
    void anUnchangedRegistryNeedsNoRemapAtAll() {
        RegistrySnapshot snapshot = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .add(Identifier.of("strata:stone"), 1)
                .build();

        RegistryRemap remap = snapshot.remapTo(snapshot, rejecting());

        assertTrue(remap.isIdentity(), "an identical id space must not build a table");
        assertFalse(remap.isLossy());
        assertEquals(1, remap.map(1));
    }

    @Test
    void reorderingBlocksRemapsEveryStateByOffset() {
        /*
         * The exact failure the snapshot exists to prevent: an addon loading earlier
         * than last time shifts every id after it. Without a remap, stone would read
         * back as copper.
         */
        RegistrySnapshot saved = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)      // 0
                .add(Identifier.of("strata:stone"), 1)    // 1
                .add(Identifier.of("strata:stair"), 4)    // 2..5
                .build();

        RegistrySnapshot current = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)      // 0
                .add(Identifier.of("myaddon:copper"), 2)  // 1..2  inserted ahead
                .add(Identifier.of("strata:stone"), 1)    // 3
                .add(Identifier.of("strata:stair"), 4)    // 4..7
                .build();

        RegistryRemap remap = saved.remapTo(current, rejecting());

        assertFalse(remap.isIdentity());
        assertFalse(remap.isLossy(), "nothing was removed, so nothing is lost");
        assertEquals(0, remap.map(0));
        assertEquals(3, remap.map(1));

        // Every state of the stair keeps its property values, not just the block.
        int[] remappedStairStates = {remap.map(2), remap.map(3), remap.map(4), remap.map(5)};
        assertArrayEquals(new int[]{4, 5, 6, 7}, remappedStairStates);
    }

    @Test
    void aRemovedAddonRoundTripsThroughThePlaceholderPolicy() {
        RegistrySnapshot saved = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)      // 0
                .add(Identifier.of("myaddon:copper"), 2)  // 1..2
                .add(Identifier.of("strata:stone"), 1)    // 3
                .build();

        RegistrySnapshot current = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .add(Identifier.of("strata:stone"), 1)
                .build();

        RecordingPolicy policy = new RecordingPolicy(100);
        RegistryRemap remap = saved.remapTo(current, policy);

        assertEquals(1, remap.unknownRuns());
        assertTrue(remap.isLossy());

        /*
         * The blocks the removed addon placed must not become air. Every state of the
         * missing block is offered to the policy, so a placeholder can preserve which
         * state each voxel held.
         */
        assertEquals(List.of("myaddon:copper@0/2", "myaddon:copper@1/2"), policy.seen);
        assertEquals(100, remap.map(1));
        assertEquals(101, remap.map(2));

        // The blocks that survived are still remapped correctly around the gap.
        assertEquals(0, remap.map(0));
        assertEquals(1, remap.map(3));
    }

    @Test
    void aBlockThatGainedAPropertyKeepsItsBlockAndLosesItsState() {
        RegistrySnapshot saved = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .add(Identifier.of("strata:slab"), 1)     // 1, no properties yet
                .build();

        RegistrySnapshot current = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .add(Identifier.of("strata:slab"), 4)     // 1..4, gained a facing
                .build();

        RegistryRemap remap = saved.remapTo(current, rejecting());

        assertEquals(1, remap.collapsedRuns());
        assertEquals(0, remap.unknownRuns());
        assertEquals(1, remap.map(1), "the slab survives as its first state");
    }

    @Test
    void anIdOutsideTheSavedSpaceIsRefusedRatherThanGuessedAt() {
        RegistrySnapshot saved = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .build();
        RegistrySnapshot current = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:air"), 1)
                .add(Identifier.of("strata:stone"), 1)
                .build();

        RegistryRemap remap = saved.remapTo(current, rejecting());

        assertThrows(IllegalArgumentException.class, () -> remap.map(7));
        assertThrows(IllegalArgumentException.class, () -> remap.map(-1));
    }

    @Test
    void remappingAcrossDifferentRegistriesIsRefused() {
        RegistrySnapshot blocks = RegistrySnapshot.builder(Identifier.of("strata:blocks"))
                .add(Identifier.of("strata:stone"), 1)
                .build();
        RegistrySnapshot items = RegistrySnapshot.builder(Identifier.of("strata:items"))
                .add(Identifier.of("strata:stone"), 1)
                .build();

        assertThrows(IllegalArgumentException.class, () -> blocks.remapTo(items, rejecting()));
    }

    @Test
    void remappingWithoutAnUnknownPolicyIsRefused() {
        RegistrySnapshot snapshot = RegistrySnapshot.builder(REGISTRY)
                .add(Identifier.of("strata:stone"), 1)
                .build();

        assertThrows(IllegalArgumentException.class, () -> snapshot.remapTo(snapshot, null));
    }
}
