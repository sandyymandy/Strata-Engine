package engine.strata.api.event;

// ===============================================================
// EventResult
// ===============================================================

/**
 * The verdict a listener returns from a cancellable event.
 *
 * <p>A {@code void} callback cannot veto anything, so any event that represents
 * an action the engine is <em>about</em> to take &mdash; placing a block,
 * damaging an entity, a player interacting &mdash; uses a callback returning this
 * type instead. Such an event's combiner stops at the first listener returning
 * something other than {@link #PASS}, so one decisive listener settles the
 * outcome without the remainder running; see {@link EventFactory} for the shape.
 *
 * <p>Cancellable events fired on the <strong>server</strong> are authoritative.
 * The same event fired on the client is advisory only &mdash; useful for
 * prediction and feedback, never for gating a rule, because a modified client
 * can return whatever it likes. Rules belong on the server side.
 */
public enum EventResult {

    /**
     * No opinion; continue to the next listener and, if none objects, let the
     * default engine behaviour proceed.
     */
    PASS,

    /**
     * Explicitly permit the action and stop consulting further listeners.
     *
     * <p>Distinct from {@link #PASS}: this overrides a later listener that would
     * have denied, and can also override a default engine rule that would
     * otherwise refuse the action.
     */
    ALLOW,

    /** Refuse the action and stop consulting further listeners. */
    DENY;

    /** @return {@code true} for anything other than {@link #PASS}. */
    public boolean isDecisive() {
        return this != PASS;
    }

    /** @return {@code true} if the action must not proceed. */
    public boolean isDenied() {
        return this == DENY;
    }
}
