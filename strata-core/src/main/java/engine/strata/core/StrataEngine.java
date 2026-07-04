package engine.strata.core;

import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.rendering.RenderEngineConfig;
import engine.helios.rendering.loop.GameApplication;
import engine.helios.rendering.loop.RenderLoop;
import engine.helios.util.HeliosLog;
import engine.helios.util.RenderInitException;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.core.resource.CoreResourceBootstrap;

import java.nio.file.Path;

// ===============================================================
// StrataEngine
// ===============================================================

/**
 * Top-level entry point that assembles and runs the Strata engine.
 *
 * <p>This is the single façade a host &mdash; whether the production Loader or a
 * developer harness &mdash; uses to bring the engine online. It wires the three
 * pieces the runtime needs together in the correct order:
 *
 * <ol>
 *   <li>installs Core's resource system into the API {@link ResourceProvider}
 *       (so the streaming addon filesystem is available to shaders and assets),</li>
 *   <li>creates the {@link HeliosRenderEngine} (window + Vulkan deferred backend)
 *       against that resource manager and a shader cache directory,</li>
 *   <li>runs a {@link RenderLoop} driving the supplied {@link GameApplication}
 *       until the window closes.</li>
 * </ol>
 *
 * <p>All file locations are supplied as NIO {@link Path Paths} bound by the host
 * from its instance context; the engine never hardcodes a path or separator.
 * Failures at any wiring step propagate as fail-fast {@link RenderInitException}s
 * with actionable context rather than leaving a half-built engine.
 */
public final class StrataEngine {

    private static final HeliosLog LOG = HeliosLog.of("Strata");

    /** Default fixed logic rate when the host does not specify one. */
    public static final int DEFAULT_TICKS_PER_SECOND = 60;

    private final HeliosRenderEngine renderEngine;
    private final ResourceManager resources;
    private final int ticksPerSecond;

    private StrataEngine(HeliosRenderEngine renderEngine,
                         ResourceManager resources,
                         int ticksPerSecond) {
        this.renderEngine = renderEngine;
        this.resources = resources;
        this.ticksPerSecond = ticksPerSecond;
    }

    // ===============================================================
    // Bootstrap
    // ===============================================================

    /**
     * Boots the engine: installs the resource system, creates the render engine,
     * and returns a ready instance the host can {@link #run(GameApplication)}.
     *
     * @param config               the render engine configuration (window, api, vsync).
     * @param shaderCacheDirectory  directory for runtime-compiled SPIR-V caching,
     *                              resolved by the host from its instance context.
     * @param ticksPerSecond        the fixed logic rate.
     * @return a booted engine instance.
     * @throws RenderInitException if any wiring step fails.
     */
    public static StrataEngine boot(RenderEngineConfig config,
                                    Path shaderCacheDirectory,
                                    int ticksPerSecond) {
        if (config == null) {
            throw new RenderInitException("[Strata] - Error - RenderEngineConfig must not be null");
        }
        if (shaderCacheDirectory == null) {
            throw new RenderInitException(
                    "[Strata] - Error - A shader cache directory Path is required");
        }
        if (ticksPerSecond <= 0) {
            throw new RenderInitException(
                    "[Strata] - Error - ticksPerSecond must be positive, got " + ticksPerSecond);
        }

        /*
         * Publish Core's streaming resource system so shaders and assets resolve
         * through the addon virtual filesystem. In a full boot the Loader mounts
         * packs into this manager during Phase 2; a developer harness may mount
         * its own before running.
         */
        CoreResourceBootstrap.install();
        ResourceManager resources = ResourceProvider.resourceManager();

        HeliosRenderEngine renderEngine =
                HeliosRenderEngine.create(config, resources, shaderCacheDirectory);

        LOG.status("Ready", "Strata engine booted ({} tps, api {})",
                ticksPerSecond, config.api());
        return new StrataEngine(renderEngine, resources, ticksPerSecond);
    }

    // ===============================================================
    // Run
    // ===============================================================

    /**
     * Runs the given game on the engine loop until the window closes, then shuts
     * the engine down. This call blocks for the lifetime of the game.
     *
     * @param game the game application to drive.
     */
    public void run(GameApplication game) {
        if (game == null) {
            throw new RenderInitException("[Strata] - Error - GameApplication must not be null");
        }
        try {
            new RenderLoop(renderEngine, game, ticksPerSecond).run();
        } finally {
            shutdown();
        }
    }

    /**
     * Releases the render engine and all GPU/window resources. Idempotent.
     */
    public void shutdown() {
        renderEngine.shutdown();
        LOG.status("Shutdown", "Strata engine shut down");
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the underlying render engine. */
    public HeliosRenderEngine renderEngine() {
        return renderEngine;
    }

    /** @return the shared resource manager. */
    public ResourceManager resources() {
        return resources;
    }
}
