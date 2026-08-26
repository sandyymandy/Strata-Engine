package engine.strata.common.interaction;

// ===============================================================
// InteractionInput
// ===============================================================

/**
 * What the player pressed this tick, as far as interaction is concerned.
 *
 * <p>Interaction used to read the keybind layer directly, which is only possible
 * where there is a keyboard. On an authoritative server there is not: the player is a
 * server-side entity whose intent arrives over a connection, so the keys are read
 * where they are pressed and the result travels as values.
 *
 * <p>The pressed fields are edge-triggered &mdash; true on the tick the key went
 * down, not while it is held &mdash; except {@link #holdPlace()}, which is
 * level-triggered because it exists to place a run of blocks while held.
 *
 * @param grab       the grab/place primary action was pressed.
 * @param place      the place action was pressed.
 * @param remove     the remove action was pressed.
 * @param interact   the interact action was pressed.
 * @param holdPlace  the debug continuous-place key is held.
 * @param scroll     mouse-wheel steps since the last tick, for the block picker.
 */
public record InteractionInput(
        boolean grab, boolean place, boolean remove, boolean interact,
        boolean holdPlace, int scroll) {

    /** Nothing pressed, for a tick with no input to apply. */
    public static final InteractionInput NONE =
            new InteractionInput(false, false, false, false, false, 0);
}
