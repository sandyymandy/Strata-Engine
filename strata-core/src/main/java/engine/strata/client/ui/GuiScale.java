package engine.strata.client.ui;

// ===============================================================
// GuiScale
// ===============================================================

/**
 * How many physical pixels one logical UI unit is worth.
 *
 * <p>Whole numbers only. The font is a bitmap with no hinting behind it, so a fractional
 * factor resamples every glyph and the result is a blurrier UI than the one being scaled
 * up to fix.
 */
public final class GuiScale {

    /**
     * The logical width the automatic rule tries not to exceed.
     *
     * <p>Chosen so a 1080p display lands on 2&times;: below this the UI is small enough
     * that a player has to lean in, which is the problem being solved rather than a
     * preference being guessed at.
     */
    private static final int TARGET_LOGICAL_WIDTH = 960;

    private static final int TARGET_LOGICAL_HEIGHT = 540;

    public static final int MAX = 6;

    private GuiScale() {
    }

    /**
     * @return the largest whole factor that keeps the logical surface at least the target
     *         size, and never less than one.
     */
    public static int automatic(int framebufferWidth, int framebufferHeight) {
        int scale = 1;
        while (scale < MAX
                && framebufferWidth / (scale + 1) >= TARGET_LOGICAL_WIDTH
                && framebufferHeight / (scale + 1) >= TARGET_LOGICAL_HEIGHT) {
            scale++;
        }
        return scale;
    }

    /**
     * Resolves what a config asked for.
     *
     * @param requested what the player set, or {@code 0} to decide automatically.
     * @return a usable factor, clamped to something that leaves a surface to draw on.
     */
    public static int resolve(int requested, int framebufferWidth, int framebufferHeight) {
        if (requested <= 0) {
            return automatic(framebufferWidth, framebufferHeight);
        }
        /*
         * Clamped against the framebuffer as well as the maximum: a scale that leaves
         * fewer logical units than a widget needs is a UI nobody can use, and a player who
         * set it on a larger monitor should not be locked out on a smaller one.
         */
        int fits = Math.max(1, Math.min(framebufferWidth / 320, framebufferHeight / 180));
        return Math.max(1, Math.min(Math.min(requested, MAX), fits));
    }
}
