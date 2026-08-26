package engine.helios.rendering.rendering.loop;

// ===============================================================
// FramerateCap
// ===============================================================

/**
 * The selectable frame-rate limiting modes: an uncapped loop, a set of preset
 * frame caps, or display-synced (V-Sync) presentation.
 *
 * <p>Two independent mechanisms realise these modes. The preset caps are enforced
 * on the CPU by a {@link FrameLimiter} that paces the main loop to the target
 * frame time, and they run with a non-V-Synced present mode so the cap, not the
 * display, governs the rate. {@link #VSYNC} instead requests a FIFO present mode
 * and lets the display refresh pace the loop, with no CPU limiter. {@link #UNCAPPED}
 * runs the loop as fast as it can with neither a limiter nor V-Sync.
 */
public enum FramerateCap {

    UNCAPPED(0, "Uncapped"),
    FPS_30(30, "30 FPS"),
    FPS_60(60, "60 FPS"),
    FPS_120(120, "120 FPS"),
    FPS_144(144, "144 FPS"),
    FPS_180(180, "180 FPS"),
    FPS_240(240, "240 FPS"),
    VSYNC(0, "VSync");

    private final int fps;
    private final String displayName;

    FramerateCap(int fps, String displayName) {
        this.fps = fps;
        this.displayName = displayName;
    }

    /** @return the target frames per second, or 0 for {@link #UNCAPPED} and {@link #VSYNC}. */
    public int getFps() {
        return fps;
    }

    public String getDisplayName() {
        return displayName;
    }

    /** @return {@code true} if this mode requests a V-Synced (FIFO) present mode. */
    public boolean isVsync() {
        return this == VSYNC;
    }

    /** @return {@code true} if the CPU frame limiter should pace the loop to {@link #getFps()}. */
    public boolean isCapped() {
        return fps > 0;
    }

    /**
     * @return the next mode in declaration order, wrapping around, for cycling
     *         through the options from a single keybind.
     */
    public FramerateCap next() {
        FramerateCap[] all = values();
        return all[(ordinal() + 1) % all.length];
    }

    @Override
    public String toString() {
        return displayName;
    }
}
