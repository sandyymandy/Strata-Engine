package engine.strata.client.ui;

// ===============================================================
// Panel
// ===============================================================

/**
 * A self-contained UI screen. A panel draws its contents each frame through a
 * {@link UiBuilder} and may optionally handle pointer input. Panels are set on
 * the client with {@code client.setPanel(new SomePanel())} and swapped freely.
 *
 * <p>Implementations should be stateless with respect to rendering — they are
 * asked to redraw every frame — but may hold their own logical state (toggles,
 * selections, scroll offsets, etc.).
 */
public interface Panel {

    /**
     * Draws the panel for this frame.
     *
     * @param ui the drawing surface, in screen-pixel space.
     */
    void render(UiBuilder ui);

    /**
     * Given everything that happened this frame, before {@link #render}. Optional; the
     * default does nothing.
     */
    default void input(UiInput in, UiBuilder ui) {
    }

    /** Called when this panel becomes the active panel. Optional. */
    default void onAttach() {
    }

    /** Called when this panel is replaced by another. Optional. */
    default void onDetach() {
    }
}
