package engine.strata.client.network;

import engine.strata.client.network.PredictedInputRing.PredictedInput;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// PredictedInputRingTest
// ===============================================================

/**
 * Covers the bookkeeping a correction depends on, which is the half of prediction that
 * can be got wrong without any of it looking wrong until the link is slow.
 */
final class PredictedInputRingTest {

    // ===============================================================
    // Acknowledging
    // ===============================================================

    @Test
    void anAnswerDropsEverythingUpToItAndReturnsItsOwnEntry() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(1, 1, 0, 0));
        ring.add(at(2, 2, 0, 0));
        ring.add(at(3, 3, 0, 0));

        PredictedInput acknowledged = ring.dropThrough(2);

        assertNotNull(acknowledged);
        assertEquals(2, acknowledged.sequence());
        assertEquals(2, acknowledged.x(), "the comparison is against what was believed "
                + "at that sequence, not against wherever the player is now");
        assertEquals(1, ring.size(), "only the inputs after it are still unanswered");
    }

    @Test
    void anAnswerForASequenceNeverPredictedComparesAgainstNothing() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(5, 0, 0, 0));
        ring.add(at(6, 0, 0, 0));

        /* Sequences 1–4 were sent while prediction was held, so none were recorded. */
        assertNull(ring.dropThrough(3),
                "an older entry is the answer to a different question; correcting "
                        + "against it would move the player back several inputs");
        assertEquals(2, ring.size(), "and nothing it did not answer may be dropped");
    }

    @Test
    void anAnswerThatSkipsPastAnEntryDoesNotCompareAgainstTheOneBefore() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(1, 0, 0, 0));
        ring.add(at(4, 0, 0, 0));

        /* The server answers 2: entry 1 is settled, but 2 itself was never predicted. */
        assertNull(ring.dropThrough(2));
        assertEquals(1, ring.size());
    }

    @Test
    void anAnswerForEverythingEmptiesTheRing() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(1, 0, 0, 0));
        ring.add(at(2, 0, 0, 0));

        assertNotNull(ring.dropThrough(2));
        assertTrue(ring.isEmpty(), "nothing is left to replay when nothing is unanswered");
    }

    @Test
    void anAnswerOlderThanEverythingHeldChangesNothing() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(10, 0, 0, 0));

        assertNull(ring.dropThrough(9));
        assertEquals(1, ring.size());
    }

    // ===============================================================
    // The bound
    // ===============================================================

    @Test
    void theRingRefusesToGrowPastItsCapacity() {
        PredictedInputRing ring = new PredictedInputRing(3);

        assertTrue(ring.add(at(1, 0, 0, 0)));
        assertTrue(ring.add(at(2, 0, 0, 0)));
        assertTrue(ring.add(at(3, 0, 0, 0)));
        assertFalse(ring.add(at(4, 0, 0, 0)),
                "an unbounded ring is a disconnected client simulating forever");
        assertEquals(3, ring.size(), "and the refused entry is not stored");
    }

    @Test
    void aCapacityOfNothingIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new PredictedInputRing(0));
    }

    // ===============================================================
    // Replaying
    // ===============================================================

    @Test
    void whatIsPendingIsDrainedOldestFirst() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(1, 0, 0, 0));
        ring.add(at(2, 0, 0, 0));
        ring.add(at(3, 0, 0, 0));
        ring.dropThrough(1);

        List<Integer> order = new ArrayList<>();
        for (PredictedInput entry : ring.drainPending()) {
            order.add(entry.sequence());
        }

        assertEquals(List.of(2, 3), order,
                "a replay that ran them out of order would produce a position no run "
                        + "of these inputs could have produced");
        assertTrue(ring.isEmpty(), "draining hands them over; the replay puts them back");
    }

    @Test
    void everyReplayedEntryIsRewrittenNotJustTheLast() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(at(1, 1, 0, 0));
        ring.add(at(2, 2, 0, 0));
        ring.add(at(3, 3, 0, 0));

        /* What a replay does: re-add each entry with where the step actually left it. */
        int step = 0;
        for (PredictedInput entry : ring.drainPending()) {
            step++;
            ring.add(entry.landingAt(100 + step, 0, 0));
        }

        PredictedInput oldest = ring.dropThrough(1);
        assertNotNull(oldest);
        assertEquals(101, oldest.x(),
                "the server acknowledges in order, so the next answer is compared "
                        + "against the entry the replay passed through first — leaving "
                        + "it stale corrects, replays and does it again every tick");
    }

    @Test
    void aReplayLeavesTheInputItselfAlone() {
        PredictedInputRing ring = new PredictedInputRing();
        ring.add(new PredictedInput(1, 0.5f, -0.25f, 0f, 7, 42.0f, 0, 0, 0));

        for (PredictedInput entry : ring.drainPending()) {
            ring.add(entry.landingAt(1, 2, 3));
        }

        PredictedInput rewritten = ring.dropThrough(1);
        assertNotNull(rewritten);
        assertEquals(0.5f, rewritten.forward());
        assertEquals(-0.25f, rewritten.strafe());
        assertEquals(7, rewritten.flags());
        assertEquals(42.0f, rewritten.yaw(),
                "the yaw the server turned this input by is part of the input");
    }

    @Test
    void drainingAnEmptyRingGivesNothing() {
        PredictedInputRing ring = new PredictedInputRing();

        assertTrue(ring.drainPending().isEmpty());
        assertTrue(ring.isEmpty());
    }

    // ===============================================================
    // The threshold
    // ===============================================================

    @Test
    void anAgreeingAnswerIsNotACorrection() {
        assertFalse(ClientPrediction.exceedsThreshold(0, 0, 0),
                "both sides run the same solver over the same inputs; agreement is "
                        + "the normal case and applying it would be a discontinuity "
                        + "for its own sake");
    }

    @Test
    void aGapUnderTheThresholdIsLeftAlone() {
        double justUnder = ClientPrediction.CORRECTION_THRESHOLD * 0.9;

        assertFalse(ClientPrediction.exceedsThreshold(justUnder, 0, 0));
    }

    @Test
    void aGapOverTheThresholdCorrects() {
        double justOver = ClientPrediction.CORRECTION_THRESHOLD * 1.1;

        assertTrue(ClientPrediction.exceedsThreshold(justOver, 0, 0));
    }

    @Test
    void theThresholdIsADistanceRatherThanAnAxis() {
        /* Each axis alone is under it; together they are not. */
        double perAxis = ClientPrediction.CORRECTION_THRESHOLD * 0.7;

        assertFalse(ClientPrediction.exceedsThreshold(perAxis, 0, 0));
        assertTrue(ClientPrediction.exceedsThreshold(perAxis, perAxis, perAxis),
                "a player off by that much on every axis is off by more than the "
                        + "threshold, and a per-axis check would miss it");
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static PredictedInput at(int sequence, double x, double y, double z) {
        return new PredictedInput(sequence, 0, 0, 0, 0, 0, x, y, z);
    }
}
