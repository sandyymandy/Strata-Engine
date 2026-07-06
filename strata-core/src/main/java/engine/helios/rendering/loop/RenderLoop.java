package engine.helios.rendering.loop;

import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.util.HeliosLog;

// ===============================================================
// RenderLoop
// ===============================================================

/**
 * The engine's main loop: it pumps window events, advances fixed-rate logic
 * ticks, and drives one render frame per iteration until the window is asked to
 * close.
 *
 * <p>The loop is the single owner of cadence. Each iteration it:
 * <ol>
 *   <li>polls window/input events via the render engine,</li>
 *   <li>advances the {@link EngineClock} and drains all due fixed ticks into
 *       {@link GameApplication#onTick(float)},</li>
 *   <li>renders one frame, handing the game's camera and lighting to Helios and
 *       invoking {@link GameApplication#onFrame} inside the geometry pass with
 *       the interpolation factor from {@link EngineClock#partialTicks()}.</li>
 * </ol>
 *
 * <p>Game code never touches the window, the clock, or Vulkan directly &mdash;
 * it only implements {@link GameApplication}. The loop guarantees ordered
 * startup and shutdown even if the frame body throws, so GPU resources are
 * always released.
 */
public final class RenderLoop {

    private static final HeliosLog LOG = HeliosLog.of("Loop");

    private final HeliosRenderEngine engine;
    private final GameApplication game;
    private final EngineClock clock;
    private final float tickSeconds;

    private volatile boolean running;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a loop binding a render engine to a game at a fixed tick rate.
     *
     * @param engine         the initialized render engine.
     * @param game           the game application to drive.
     * @param ticksPerSecond the fixed logic rate (e.g. {@code 60}).
     */
    public RenderLoop(HeliosRenderEngine engine, GameApplication game, int ticksPerSecond) {
        this.engine = engine;
        this.game = game;
        this.clock = new EngineClock(ticksPerSecond);
        this.tickSeconds = 1.0f / ticksPerSecond;
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Runs the loop to completion: starts the game, iterates until the window
     * closes or {@link #stop()} is called, then stops the game. Always releases
     * game resources, even on an exception from within the loop body.
     */
    public void run() {
        LOG.status("Start", "Entering render loop; starting game application");
        game.onStart(engine);
        this.running = true;

        try {
            while (running && !engine.shouldClose()) {
                engine.pollEvents();

                clock.advance();
                while (clock.consumeTick()) {
                    game.onTick(tickSeconds);
                }

                /*
                 * Pre-frame GPU work (mesh upload, disposal) runs here, outside
                 * the acquire/record/submit window renderFrame owns, so transfer
                 * submissions never interleave with the frame's own submission.
                 */
                game.onPreFrame(engine);

                engine.renderFrame(
                        game.camera(),
                        game.lighting(),
                        clock.frameDeltaSeconds(),
                        clock.partialTicks(),
                        game::onFrame);
            }
        } finally {
            this.running = false;
            LOG.status("Stop", "Exiting render loop after {} frames ({} fps last measured)",
                    clock.frameCount(), clock.measuredFps());
            game.onStop();
        }
    }

    /**
     * Requests the loop to stop after the current iteration. Safe to call from
     * another thread (for example, an input handler).
     */
    public void stop() {
        this.running = false;
    }

    /**
     * @return the engine clock, exposing frame timing and measured FPS.
     */
    public EngineClock clock() {
        return clock;
    }
}
