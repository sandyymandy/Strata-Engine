package engine.strata.core.client.frontend.render;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.world.World;
import engine.strata.core.world.render.ChunkRenderer;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;

// ===============================================================
// MasterRenderer
// ===============================================================

/**
 * The single owner of the client's frame rendering. It holds the
 * {@link RenderPipeline}, the {@link ChunkRenderer}, and the scene lighting, and
 * turns a world plus a camera into a rendered deferred frame.
 *
 * <p>This replaces scattered render calls with one clear flow: pre-frame GPU
 * work (mesh upload and disposal) happens outside the frame; the pipeline's
 * ordered stages populate the frame draw list; and the deferred backend consumes
 * that list through its geometry, lighting, and present passes. There is exactly
 * one place that decides what is drawn and in what order &mdash; the pipeline
 * &mdash; and one place that drives the GPU &mdash; here.
 */
public final class MasterRenderer {

    private static final Logger LOG = CoreLogger.get(MasterRenderer.class);

    private final HeliosRenderEngine engine;
    private final Camera camera;
    private final RenderPipeline pipeline = new RenderPipeline();
    private final SceneLighting lighting = new SceneLighting();

    private final ChunkRenderer chunkRenderer;
    private engine.strata.core.debug.DebugRenderer debugRenderer;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param engine the GPU render engine.
     * @param camera the client camera.
     * @param world  the world whose chunks and entities are rendered.
     */
    public MasterRenderer(HeliosRenderEngine engine, Camera camera, World world) {
        this.engine = engine;
        this.camera = camera;
        this.chunkRenderer = new ChunkRenderer(
                world.getChunkManager(), world.getChunkMeshBuilder(), engine, camera);

        configureLighting();
        buildPipeline();
        LOG.info("[MasterRenderer] - Init - Render pipeline configured with {} stage(s)",
                pipeline.stageCount());
    }

    private void configureLighting() {
        /*
         * Sky zenith colour — fed into the hemisphere ambient in the lighting shader
         * so shaded side/bottom faces receive a blue-sky bounce rather than going black.
         * Keep this consistent with the zenith colour baked into the sky gradient in
         * lighting.frag (vec3(0.10, 0.32, 0.72) × a reasonable ambient scale).
         */
        lighting.setAmbient(0.12f, 0.22f, 0.38f);

        /*
         * Sun: mid-afternoon angle, warm white light, moderate intensity.
         * Direction points FROM sun TO scene; the shader negates it for the
         * toward-sun vector used in BRDF evaluation.
         */
        lighting.setSun(new SceneLighting.DirectionalLight(
                new Vector3f(-0.40f, -0.75f, -0.30f).normalize(),
                new Vector3f(1.0f, 0.95f, 0.85f),
                2.8f));

        lighting.setExposure(1.2f);
    }

    /**
     * Registers the render stages in draw order. World opaque chunks are the only
     * stage this pass; entity and debug stages slot into their phases as those
     * systems come online, without touching the frame driver.
     */
    private void buildPipeline() {
        pipeline.register(RenderPipeline.StagePhase.WORLD_OPAQUE, "Chunks",
                (draws, partialTicks, deltaSeconds) -> chunkRenderer.submit(draws));
    }

    // ===============================================================
    // Frame
    // ===============================================================

    /**
     * Runs pre-frame GPU work outside the record/submit window: retire meshes
     * whose in-flight window has passed, upload freshly-meshed chunks, and drop
     * meshes for unloaded chunks. Must be called before {@link #render}.
     */
    public void beginFrame() {
        chunkRenderer.beginFrame();
        chunkRenderer.processUploads();
        chunkRenderer.pruneOrphans();
        if (debugRenderer != null) debugRenderer.beginFrame();
    }

    /**
     * Renders one deferred frame: the pipeline stages populate the geometry draw
     * list, which the backend shades through its geometry, lighting, and present
     * passes.
     *
     * @param partialTicks the fixed-tick interpolation factor in {@code [0,1]}.
     * @param deltaSeconds wall-clock seconds since the previous frame.
     */
    public void render(float partialTicks, float deltaSeconds) {
        engine.renderFrame(
                camera,
                lighting,
                deltaSeconds,
                partialTicks,
                (frame, draws) -> pipeline.execute(draws, partialTicks, deltaSeconds));
    }

    // ===============================================================
    // Access & Teardown
    // ===============================================================

    public RenderPipeline pipeline() {
        return pipeline;
    }

    public SceneLighting lighting() {
        return lighting;
    }

    public ChunkRenderer chunkRenderer() {
        return chunkRenderer;
    }

    /** Wires the debug renderer so its meshes are rebuilt each {@link #beginFrame()}. */
    public void setDebugRenderer(engine.strata.core.debug.DebugRenderer dr) {
        this.debugRenderer = dr;
    }

    public void cleanup() {
        chunkRenderer.dispose();
        LOG.info("[MasterRenderer] - Shutdown - Renderer cleaned up");
    }
}
