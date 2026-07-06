package engine.strata.core.client;

import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.helios.addon.ShaderPack;
import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.rendering.RenderEngineConfig;
import engine.helios.rendering.loop.EngineClock;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.core.client.backend.ClientBackEnd;
import engine.strata.core.client.frontend.ClientFrontEnd;
import engine.strata.core.entity.Entities;
import engine.strata.core.input.InputSystem;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.block.BlockMaterial;
import engine.strata.core.world.block.Blocks;
import engine.strata.core.world.render.MaterialRegistry;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;

// ===============================================================
// StrataClient
// ===============================================================

/**
 * The client application: owner of the window and render engine, the simulation
 * back end, and the render front end, and the driver of the main loop.
 *
 * <p>This is the modern counterpart of the original engine's {@code StrataClient}.
 * It is created and run by the base plugin's client entrypoint rather than by a
 * standalone launcher with a {@code main} method &mdash; the loader fires the
 * client stage, which constructs this class and calls {@link #run()}. The loop
 * itself is unchanged in spirit: process input, advance simulation on a fixed
 * timestep, then render with interpolation between ticks.
 *
 * <p>Boot order matters and is fixed here: create the engine and window, resolve
 * and bake the block materials into the bindless system (so the very first chunk
 * mesh has valid material indices), then build the world, player, and renderer.
 */
public final class StrataClient {

    private static final Logger LOG = CoreLogger.get(StrataClient.class);

    private static final int TICKS_PER_SECOND = 60;
    private static final long WORLD_SEED = 20260704L;

    private static StrataClient instance;

    private final HeliosRenderEngine engine;
    private final InputSystem input;
    private final MaterialRegistry materials;
    private final ClientBackEnd backEnd;
    private final ClientFrontEnd frontEnd;

    private final EngineClock clock = new EngineClock(TICKS_PER_SECOND);

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Boots the client: engine and window, materials, world, and renderer.
     *
     * @param shaderCacheDir the directory runtime-compiled SPIR-V is cached under.
     */
    public StrataClient(Path shaderCacheDir) {
        instance = this;

        RenderEngineConfig config = RenderEngineConfig.windowed("StrataEngine", 1280, 720);
        this.engine = HeliosRenderEngine.create(config, resolveResources(), shaderCacheDir);

        this.input = new InputSystem(engine.windowHandle());

        this.materials = new MaterialRegistry();
        bakeMaterials();

        this.backEnd = new ClientBackEnd(input, materials, WORLD_SEED);
        this.frontEnd = new ClientFrontEnd(engine, input, backEnd.getWorld());
        this.frontEnd.focusOn(backEnd.getPlayer());

        LOG.info("[StrataClient] - Init - Client constructed");
    }

    /**
     * Resolves the shared streaming resource manager Core installed into the API
     * resource provider during its pre-launch entrypoint.
     */
    private static ResourceManager resolveResources() {
        return ResourceProvider.resourceManager();
    }

    /**
     * Activates the default shader pack, then registers and bakes every block's
     * face materials into the bindless material buffer before any chunk is meshed.
     */
    private void bakeMaterials() {
        engine.useShaderPack(ShaderPack.DEFAULT);
        for (Block block : Blocks.all()) {
            BlockMaterial material = block.material();
            if (material == null) {
                continue;
            }
            for (int face = 0; face < BlockMaterial.FACE_COUNT; face++) {
                materials.register(material.face(face));
            }
        }
        materials.bake(engine);
    }

    // ===============================================================
    // Main Loop
    // ===============================================================

    /**
     * Runs the main loop until the window closes: process input, advance
     * simulation on the fixed tick, and render with partial-tick interpolation.
     * Returns only when the client has fully shut down.
     */
    public void run() {
        Thread.currentThread().setName("StrataMainThread");
        LOG.info("[StrataClient] - Run - Entering main loop");

        backEnd.start();

        while (!engine.shouldClose()) {
            clock.advance();

            while (clock.consumeTick()) {
                backEnd.tick();
            }

            float partialTicks = clock.partialTicks();
            float deltaSeconds = clock.frameDeltaSeconds();

            frontEnd.beginFrame();
            frontEnd.render(partialTicks, deltaSeconds);

            engine.pollEvents();
        }

        shutdown();
    }

    // ===============================================================
    // Shutdown
    // ===============================================================

    private void shutdown() {
        LOG.info("[StrataClient] - Shutdown - Shutting down client");
        engine.waitIdle();
        frontEnd.shutDown();
        backEnd.shutdown();
        engine.shutdown();
        LOG.info("[StrataClient] - Shutdown - Client shutdown complete");
    }

    // ===============================================================
    // Access
    // ===============================================================

    public static StrataClient getInstance() {
        return instance;
    }

    public HeliosRenderEngine getEngine() {
        return engine;
    }

    public ClientBackEnd getBackEnd() {
        return backEnd;
    }

    public ClientFrontEnd getFrontEnd() {
        return frontEnd;
    }
}
