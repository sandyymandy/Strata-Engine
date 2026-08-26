package engine.strata.server.network;

import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ServerInputQueueTest
// ===============================================================

/**
 * Covers the rules the queue exists to enforce: one input consumed is one step, no
 * input consumed is no step, and a queue deeper than it needs to be is drained rather
 * than held — depth the server merely keeps is input lag the player feels.
 */
final class ServerInputQueueTest {

    // ===============================================================
    // One per tick
    // ===============================================================

    @Test
    void aTickAtTargetDepthConsumesOne() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(1));
        queue.offer(input(2));

        assertEquals(1, drain(queue).size(),
                "collapsing everything that arrived into one step is what dropped the "
                        + "older inputs and made the client's replay uncheckable");
        assertEquals(1, queue.depth());
    }

    @Test
    void aTickWithNothingWaitingConsumesNothing() {
        ServerInputQueue queue = new ServerInputQueue();

        queue.beginTick();

        assertNull(queue.poll(),
                "no input is no step; inventing one advances the player past a point "
                        + "the client predicted and corrects it for the server's guess");
    }

    @Test
    void inputsComeBackInTheOrderTheyWereSent() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(1));
        queue.offer(input(2));

        queue.beginTick();
        PlayerInputSBPacket first = queue.poll();
        queue.beginTick();
        PlayerInputSBPacket second = queue.poll();

        assertNotNull(first);
        assertNotNull(second);
        assertEquals(1, first.sequence());
        assertEquals(2, second.sequence());
    }

    @Test
    void aClientWhoseFirstInputsAreLostIsNotStuck() {
        ServerInputQueue queue = new ServerInputQueue();

        /* Sequences 1 and 2 never arrive. */
        queue.offer(input(3));
        queue.offer(input(4));

        assertEquals(List.of(3, 4), sequences(consumeAll(queue)),
                "a joining client pays one reorder window and then gets going; that "
                        + "needs no rule of its own beyond the gap logic");
        assertEquals(2, queue.skippedCount());
    }

    // ===============================================================
    // Draining back to the target
    // ===============================================================

    @Test
    void aBacklogIsDrainedRatherThanHeld() {
        ServerInputQueue queue = new ServerInputQueue();
        for (int i = 1; i <= 18; i++) {
            queue.offer(input(i));
        }

        int ticks = 0;
        while (queue.depth() > ServerInputQueue.TARGET_DEPTH && ticks < 100) {
            drain(queue);
            ticks++;
        }

        assertEquals(ServerInputQueue.TARGET_DEPTH, queue.depth(),
                "a backlog the server merely holds is input lag that never goes away: "
                        + "nothing is out of sync, so nothing corrects and nothing "
                        + "complains, and every keypress lands a fifth of a second late");
        assertTrue(ticks <= 20, "took " + ticks + " ticks to drain eighteen");
    }

    @Test
    void drainingTakesAtMostOneExtraPerTick() {
        ServerInputQueue queue = new ServerInputQueue();
        for (int i = 1; i <= 30; i++) {
            queue.offer(input(i));
        }

        assertEquals(1 + ServerInputQueue.MAX_DRAIN_PER_TICK, drain(queue).size(),
                "a backlog is walked off rather than teleported through; the player "
                        + "still covers the ground each input asked for");
    }

    @Test
    void aQueueAtTargetIsNotDrained() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(1));
        queue.offer(input(2));

        assertEquals(1, drain(queue).size(),
                "the target is slack to absorb drift, not a backlog to remove; a queue "
                        + "held empty stutters on the first hiccup either side has");
    }

    @Test
    void aSteadyStreamHoldsAtOnePerTick() {
        ServerInputQueue queue = new ServerInputQueue();

        for (int tick = 0; tick < 20; tick++) {
            queue.offer(input(tick + 1));
            assertEquals(1, drain(queue).size());
        }
        assertEquals(0, queue.depth(), "one in, one out leaves nothing behind");
    }

    // ===============================================================
    // Arrival order is not send order
    // ===============================================================

    @Test
    void inputsArrivingOutOfOrderAreAppliedInOrder() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(3));
        queue.offer(input(1));
        queue.offer(input(4));
        queue.offer(input(2));

        assertEquals(List.of(1, 2, 3, 4), sequences(consumeAll(queue)),
                "a link with jitter delivers packets sent milliseconds apart in either "
                        + "order; applying them as they land simulates a run of inputs "
                        + "the player never performed");
    }

    @Test
    void aDuplicateIsAppliedOnce() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(1));
        queue.offer(input(1));

        assertEquals(List.of(1), sequences(consumeAll(queue)));
        assertEquals(1, queue.staleCount());
    }

    @Test
    void aStragglerWhoseTurnHasPassedIsRefused() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(1));
        queue.offer(input(2));
        drain(queue);
        drain(queue);

        queue.offer(input(1));

        assertEquals(2, queue.lastApplied());
        assertEquals(0, queue.depth(),
                "applying it now would apply an input twice and out of order, which is "
                        + "worse than not applying it at all");
        assertEquals(1, queue.staleCount());
    }

    // ===============================================================
    // Gaps
    // ===============================================================

    @Test
    void aMissingSequenceIsWaitedForRatherThanSkippedPast() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(2));
        queue.offer(input(3));

        assertTrue(drain(queue).isEmpty(),
                "input 1 may still be in flight; taking 2 now is the reordering this "
                        + "exists to prevent");
        assertEquals(2, queue.depth());
    }

    @Test
    void aStragglerArrivingWithinTheWindowIsAppliedInPlace() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(2));
        queue.offer(input(3));
        drain(queue);

        queue.offer(input(1));

        assertEquals(List.of(1, 2, 3), sequences(consumeAll(queue)),
                "waiting is what turns reordering back into order");
        assertEquals(0, queue.skippedCount());
    }

    @Test
    void aGapIsGivenUpOnAfterTheWindow() {
        ServerInputQueue queue = new ServerInputQueue();
        queue.offer(input(2));
        queue.offer(input(3));

        List<PlayerInputSBPacket> consumed = new ArrayList<>();
        for (int tick = 0; tick <= ServerInputQueue.MAX_GAP_WAIT_TICKS + 1; tick++) {
            consumed.addAll(drain(queue));
        }

        assertEquals(List.of(2, 3), sequences(consumed),
                "waiting forever would turn one lost input into a player stalled for "
                        + "good, which is worse than the divergence it avoids");
        assertEquals(1, queue.skippedCount(), "and the loss is counted, not hidden");
    }

    @Test
    void anEmptyQueueIsNotAGap() {
        ServerInputQueue queue = new ServerInputQueue();

        for (int tick = 0; tick <= ServerInputQueue.MAX_GAP_WAIT_TICKS + 1; tick++) {
            drain(queue);
        }
        queue.offer(input(1));

        assertEquals(List.of(1), sequences(drain(queue)),
                "starvation is not reordering; a quiet client has skipped nothing");
        assertEquals(0, queue.skippedCount());
    }

    @Test
    void drainingDoesNotReachPastAGap() {
        ServerInputQueue queue = new ServerInputQueue();
        /* Deep enough to earn the drain allowance, but only from sequence 2 onwards. */
        for (int i = 2; i <= 12; i++) {
            queue.offer(input(i));
        }

        assertTrue(drain(queue).isEmpty(),
                "a queue deep because it is waiting on a gap is not a queue to drain; "
                        + "draining past the gap applies the very out-of-order run the "
                        + "sequence keying exists to prevent");
    }

    // ===============================================================
    // Overflow
    // ===============================================================

    @Test
    void aFullQueueDropsItsOldest() {
        ServerInputQueue queue = new ServerInputQueue(3);
        queue.offer(input(1));
        queue.offer(input(2));
        queue.offer(input(3));
        queue.offer(input(4));

        assertEquals(3, queue.depth());
        assertEquals(1, queue.droppedCount());

        queue.beginTick();
        PlayerInputSBPacket oldest = queue.poll();
        assertNotNull(oldest);
        assertEquals(2, oldest.sequence(),
                "the newest is closest to what the player is doing now, so the oldest "
                        + "is what goes");
    }

    @Test
    void aCapacityOfNothingIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ServerInputQueue(0));
    }

    @Test
    void nothingIsQueuedForANullInput() {
        ServerInputQueue queue = new ServerInputQueue();

        queue.offer(null);

        assertEquals(0, queue.depth());
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** One tick's worth of consumption: open the tick, then take what it allows. */
    private static List<PlayerInputSBPacket> drain(ServerInputQueue queue) {
        queue.beginTick();
        List<PlayerInputSBPacket> consumed = new ArrayList<>();
        PlayerInputSBPacket input;
        while ((input = queue.poll()) != null) {
            consumed.add(input);
        }
        return consumed;
    }

    /** Ticks until the queue stops giving anything up, for order assertions. */
    private static List<PlayerInputSBPacket> consumeAll(ServerInputQueue queue) {
        List<PlayerInputSBPacket> consumed = new ArrayList<>();
        for (int tick = 0; tick < 50 && queue.depth() > 0; tick++) {
            consumed.addAll(drain(queue));
        }
        return consumed;
    }

    private static List<Integer> sequences(List<PlayerInputSBPacket> inputs) {
        return inputs.stream().map(PlayerInputSBPacket::sequence).toList();
    }

    private static PlayerInputSBPacket input(int sequence) {
        return new PlayerInputSBPacket(0, 0, 0, 0, 0, 0, 0, sequence);
    }
}
