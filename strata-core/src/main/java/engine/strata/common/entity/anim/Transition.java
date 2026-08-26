package engine.strata.common.entity.anim;

import java.util.List;

// ===============================================================
// Transition
// ===============================================================

/**
 * A move from one state to another, and what has to be true for it.
 *
 * @param from       the state this leaves, or {@code null} for any state at all.
 * @param to         the state this enters.
 * @param conditions every one of which must pass; an empty list passes always,
 *                   which is what an exit-time-only transition wants.
 * @param crossfade  how long the outgoing state keeps contributing, in seconds.
 * @param exitTime   how far through the outgoing state this may fire, as a fraction
 *                   of its duration, or {@link #NO_EXIT_TIME} for no requirement.
 *                   {@code 1.0} means "once it has finished".
 * @param interrupt  whether this may fire while a crossfade is already running.
 */
public record Transition(
        String from,
        String to,
        List<Condition> conditions,
        float crossfade,
        float exitTime,
        boolean interrupt) {

    /** What {@code exitTime} holds when a transition may fire at any point. */
    public static final float NO_EXIT_TIME = -1.0f;

    public Transition {
        conditions = List.copyOf(conditions);
    }

    /**
     * @return {@code true} when this transition may leave any state. Authored as
     *         {@code "from": "*"}, and what "an attack interrupts whatever you were
     *         doing" is written as.
     */
    public boolean isFromAnyState() {
        return from == null;
    }

    /**
     * @param state the state a layer is currently in.
     * @return {@code true} when this transition leaves that state.
     */
    public boolean leaves(String state) {
        return isFromAnyState() || from.equals(state);
    }

    /**
     * @param parameters the entity's current parameter values.
     * @return {@code true} when every condition passes.
     */
    public boolean conditionsPass(Parameters parameters) {
        for (Condition condition : conditions) {
            if (!condition.passes(parameters)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param progress how far through the outgoing state, as a fraction.
     * @return {@code true} when this transition's exit time allows it to fire.
     */
    public boolean exitTimeReached(float progress) {
        return exitTime < 0.0f || progress >= exitTime;
    }
}
