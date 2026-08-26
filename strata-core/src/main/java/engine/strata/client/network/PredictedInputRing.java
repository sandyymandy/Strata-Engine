package engine.strata.client.network;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

// ===============================================================
// PredictedInputRing
// ===============================================================

/**
 * The inputs a client has sent and acted on but the server has not answered yet.
 *
 * <p>Separate from {@link ClientPrediction} because the invariants live here: ordered by
 * sequence, bounded, and only an <em>exact</em> sequence match counts as an answer.
 *
 * <p>Movement only. There is deliberately nowhere to put an interaction, which is what
 * stops a correction replaying a place action a dozen times.
 */
final class PredictedInputRing {

    /** Five seconds at eighty ticks. An overflow is a failed link, not a late answer. */
    static final int DEFAULT_CAPACITY = 400;

    private final Deque<PredictedInput> entries = new ArrayDeque<>();
    private final int capacity;

    PredictedInputRing() {
        this(DEFAULT_CAPACITY);
    }

    PredictedInputRing(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException(
                    "capacity must be positive");
        }
        this.capacity = capacity;
    }

    /** @return {@code false} if the ring is full; the entry is not stored. */
    boolean add(PredictedInput entry) {
        if (entries.size() >= capacity) {
            return false;
        }
        entries.addLast(entry);
        return true;
    }

    /**
     * Drops every entry the server has now accounted for.
     *
     * @return the entry for exactly {@code lastSequence}, or {@code null} if this ring
     *         never predicted it, in which case the answer should be applied outright.
     *         An older entry answers a different question, and correcting against it
     *         would move the player back several inputs.
     */
    PredictedInput dropThrough(int lastSequence) {
        PredictedInput last = null;
        while (!entries.isEmpty() && entries.peekFirst().sequence() <= lastSequence) {
            last = entries.pollFirst();
        }
        return last != null && last.sequence() == lastSequence ? last : null;
    }

    /**
     * Takes every unanswered entry out, oldest first, leaving the ring empty. The caller
     * {@link #add}s each back as it replays it, carrying the position that replay
     * produced.
     *
     * <p><em>Every</em> entry needs rewriting, not just the last — got wrong once. The
     * server acknowledges in order, so the next answer is compared against the entry the
     * replay passed through first; leaving the older ones stale makes that answer
     * disagree, correct, replay, and repeat on every tick after.
     */
    List<PredictedInput> drainPending() {
        List<PredictedInput> pending = new ArrayList<>(entries);
        entries.clear();
        return pending;
    }

    void clear() {
        entries.clear();
    }

    int size() {
        return entries.size();
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * One input that has been sent and predicted, and the position it produced.
     *
     * <p>The yaw is stored because the server turns the input by the yaw sent with it; a
     * replay using wherever the camera points now moves in a direction the server never
     * computed.
     */
    record PredictedInput(
            int sequence,
            float forward, float strafe, float vertical, int flags,
            float yaw,
            double x, double y, double z) {

        PredictedInput landingAt(double newX, double newY, double newZ) {
            return new PredictedInput(sequence, forward, strafe, vertical, flags, yaw,
                    newX, newY, newZ);
        }
    }
}
