package engine.helios.rendering.rendering.loop;

import engine.helios.physics.core.PhysicsConfig;

// ===============================================================
// EngineClock
// ===============================================================

/**
 * Frame and tick timing for the engine loop.
 *
 * <p>The engine separates two rates: a variable-rate render frame (as fast as
 * the GPU and present mode allow) and a fixed-rate logic tick (a stable
 * simulation step). Each call to {@link #advance()} measures the wall-clock
 * delta since the previous frame and accumulates it; {@link #consumeTick()}
 * then drains whole fixed steps out of that accumulator so logic runs a
 * deterministic number of times regardless of frame rate.
 *
 * <p>The leftover fraction of a step is exposed as {@link #partialTicks()}
 * &mdash; a value in {@code [0,1)} the renderer uses to interpolate between the
 * previous and current logic state, keeping motion smooth even when the render
 * rate and tick rate differ.
 *
 * <p>A frame-time clamp guards against the "spiral of death": after a long stall
 * (debugger breakpoint, GC pause) the accumulated backlog is capped so the loop
 * does not try to simulate hundreds of catch-up ticks in one frame.
 */
public final class EngineClock {

    /**
     * Fixed logic tick rate. Sourced from {@link PhysicsConfig#TICKS_PER_SECOND}
     * so the loop and the physics timestep ({@link PhysicsConfig#FIXED_DT})
     * always agree — changing the rate in one place moves both.
     */
    private final float ticksPerSecond = PhysicsConfig.TICKS_PER_SECOND;
    private final double secondsPerTick;
    private final double maxFrameSeconds;

    private long lastNanos;
    private double accumulator;
    private double frameDeltaSeconds;

    private long frameCount;
    private double fpsTimer;
    private int framesThisSecond;
    private int measuredFps;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a clock at the given fixed tick rate.
     */
    public EngineClock() {
        this.secondsPerTick = 1.0 / ticksPerSecond;
        /*
         * Cap catch-up at a quarter second of backlog. Beyond this the sim
         * simply slows down rather than freezing while it replays ticks.
         */
        this.maxFrameSeconds = 0.25;
        this.lastNanos = System.nanoTime();
    }

    // ===============================================================
    // Frame Advance
    // ===============================================================

    /**
     * Samples the wall clock, computes the frame delta, and accumulates it for
     * fixed-tick draining. Call exactly once at the top of each frame.
     */
    public void advance() {
        long now = System.nanoTime();
        double delta = (now - lastNanos) / 1_000_000_000.0;
        this.lastNanos = now;

        if (delta > maxFrameSeconds) {
            delta = maxFrameSeconds;
        }
        this.frameDeltaSeconds = delta;
        this.accumulator += delta;

        this.frameCount++;
        this.framesThisSecond++;
        this.fpsTimer += delta;
        if (fpsTimer >= 1.0) {
            this.measuredFps = framesThisSecond;
            this.framesThisSecond = 0;
            this.fpsTimer -= 1.0;
        }
    }

    /**
     * Drains one fixed logic step from the accumulator if a full step is due.
     *
     * <p>Typical usage runs this in a {@code while} loop so all due steps are
     * consumed before rendering:
     * <pre>{@code
     * clock.advance();
     * while (clock.consumeTick()) {
     *     game.tick();
     * }
     * game.render(clock.partialTicks());
     * }</pre>
     *
     * @return {@code true} if a fixed step was available and consumed.
     */
    public boolean consumeTick() {
        if (accumulator >= secondsPerTick) {
            accumulator -= secondsPerTick;
            return true;
        }
        return false;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * @return the interpolation fraction in {@code [0,1)} between the previous
     *         and current fixed tick, for smooth render interpolation.
     */
    public float partialTicks() {
        return (float) (accumulator / secondsPerTick);
    }

    /**
     * @return the interpolation fraction in {@code [0,1)} between the previous
     *         and current fixed tick, for smooth render interpolation.
     */
    public float ticksPerSecond() {
        return ticksPerSecond;
    }

    /**
     * @return the wall-clock seconds elapsed during the current frame (clamped).
     */
    public float frameDeltaSeconds() {
        return (float) frameDeltaSeconds;
    }

    /**
     * @return the most recent measured frames-per-second, updated once a second.
     */
    public int measuredFps() {
        return measuredFps;
    }

    /**
     * @return the total number of frames advanced since the clock started.
     */
    public long frameCount() {
        return frameCount;
    }
}
