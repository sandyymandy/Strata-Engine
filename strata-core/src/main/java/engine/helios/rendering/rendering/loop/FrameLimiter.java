package engine.helios.rendering.rendering.loop;

// ===============================================================
// FrameLimiter
// ===============================================================

/**
 * Paces the main loop to a target frame rate by waiting out the remainder of each
 * frame's time budget.
 *
 * <p>Used for the preset {@link FramerateCap} modes, where the CPU, not the
 * display, governs the rate. The wait is a hybrid: it sleeps for the bulk of the
 * remaining time (cheap, but coarse and subject to OS scheduling jitter) and busy-
 * spins the final sub-millisecond for accuracy. If a frame overran its budget the
 * limiter does not try to claw the time back, so a stall slows the rate for one
 * frame rather than compressing the following frames.
 *
 * <p>Single-threaded: driven only from the main loop thread.
 */
public final class FrameLimiter {

    /** Below this remaining time, busy-spin instead of sleeping, for accuracy. */
    private static final long SPIN_THRESHOLD_NANOS = 2_000_000L; // 2 ms

    /** Wall-clock time the previous limited frame was released, or 0 if unset. */
    private long lastFrameNanos = 0;

    /**
     * Waits until the target frame time for {@code targetFps} has elapsed since the
     * previous call. A non-positive target disables limiting and resets the pacing
     * baseline so the next capped frame starts cleanly.
     *
     * @param targetFps the desired frames per second, or {@code <= 0} to not limit.
     */
    public void limit(int targetFps) {
        if (targetFps <= 0) {
            lastFrameNanos = 0;
            return;
        }

        long frameNanos = 1_000_000_000L / targetFps;
        long now = System.nanoTime();
        if (lastFrameNanos == 0) {
            lastFrameNanos = now;
        }
        long target = lastFrameNanos + frameNanos;

        while ((now = System.nanoTime()) < target) {
            long remaining = target - now;
            if (remaining > SPIN_THRESHOLD_NANOS) {
                try {
                    Thread.sleep((remaining - SPIN_THRESHOLD_NANOS) / 1_000_000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } else {
                Thread.onSpinWait();
            }
        }

        /*
         * Advance the baseline to the intended target when we met it, so the
         * cadence stays steady; if the frame overran (now already past target),
         * rebase to now so we do not compress the next frames catching up.
         */
        lastFrameNanos = Math.max(target, now - frameNanos);
    }

    /** Clears the pacing baseline; call when the cap mode changes. */
    public void reset() {
        lastFrameNanos = 0;
    }
}
