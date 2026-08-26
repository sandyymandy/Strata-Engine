package engine.strata.client.ui;

import java.util.List;

// ===============================================================
// UiInput
// ===============================================================

/**
 * Everything a panel is given for one frame.
 *
 * <p>One object rather than five loose parameters, because the list only ever grows and
 * every widget wants a different subset of it.
 *
 * <p><strong>Edges, not just states.</strong> A widget wants to know a click
 * <em>happened</em>, and deriving that from a held flag means every widget keeping its own
 * copy of last frame's &mdash; the same per-widget bug written once per widget.
 *
 * @param screenWidth  framebuffer width in pixels.
 * @param screenHeight framebuffer height in pixels.
 * @param scale        physical pixels per logical unit.
 * @param mouseX       cursor X in logical units.
 * @param mouseY       cursor Y in logical units.
 * @param mouseDown    whether the primary button is held.
 * @param mousePressed whether it went down this frame.
 * @param typed        characters typed since the last frame, already in order.
 * @param keys         keys struck since the last frame, repeats included.
 * @param clipboard    the system clipboard.
 */
public record UiInput(
        int screenWidth, int screenHeight,
        float mouseX, float mouseY,
        float scale,
        boolean mouseDown, boolean mousePressed,
        String typed, List<KeyStroke> keys,
        Clipboard clipboard) {

    /** Nothing happened, for a frame that only draws. */
    public static UiInput idle(int screenWidth, int screenHeight) {
        return new UiInput(screenWidth, screenHeight, 0, 0, 1.0f, false, false,
                "", List.of(), Clipboard.NONE);
    }
}
