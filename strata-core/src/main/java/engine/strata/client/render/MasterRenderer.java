package engine.strata.client.render;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.light.SceneLighting;
import engine.strata.client.render.debug.DebugRenderer;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.World;
import engine.strata.client.render.lod.LodManager;
import engine.strata.client.render.lod.LodSectionSource;
import engine.strata.client.render.mesh.ChunkMeshBuilder;
import engine.strata.client.render.chunk.ChunkRenderer;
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
    private final LodManager lodManager;
    private final int renderDistanceChunks;
    private DebugRenderer debugRenderer;

    /**
     * A frame whose streaming work costs more than this logs its breakdown. Set just
     * above a 120 Hz frame budget: anything slower than this is a frame a player can
     * see stutter, and anything faster is not worth a log line.
     */
    private static final long SLOW_STREAMING_FRAME_NANOS = 8_000_000L;

    private long lastLodUploadNanos;
    private long lastChunkUploadNanos;
    private long peakLodUploadNanos;
    private long peakChunkUploadNanos;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param engine           the GPU render engine.
     * @param camera           the client camera.
     * @param world            the world whose chunks and entities are rendered.
     * @param chunkMeshBuilder the mesher whose finished geometry is uploaded.
     * @param materials        the baked material table the meshers index into.
     * @param lodSource        where coarse LOD sections are asked for.
     * @param renderDistance   how far, in chunks, terrain is drawn at all.
     */
    public MasterRenderer(HeliosRenderEngine engine, Camera camera, World world,
                          ChunkMeshBuilder chunkMeshBuilder, MaterialRegistry materials,
                          LodSectionSource lodSource, int renderDistance) {
        this.engine = engine;
        this.camera = camera;
        this.renderDistanceChunks = renderDistance;
        this.chunkRenderer = new ChunkRenderer(
                world.getChunkManager(), chunkMeshBuilder, engine, camera);

        /*
         * Coarse LOD terrain beyond the full-detail radius. Owned here (render side)
         * and drawn through the chunk renderer's occlusion path, but reconciled on
         * the world's streaming thread — which is why it listens for streaming passes
         * rather than being handed to the world as a collaborator. That reconciliation
         * costs as much as the streaming pass itself and must stay off the tick.
         */
        this.lodManager = new LodManager(lodSource, engine, materials);
        lodManager.setRenderDistance(renderDistance);
        world.setStreamingListener(lodManager::update);
        chunkRenderer.setLodManager(lodManager);

        // The build worker idles until the first streaming pass gives it work.
        lodManager.start();

        configureLighting();
        buildPipeline();
        LOG.info("Render pipeline configured with {} stage(s)",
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
        long start = System.nanoTime();
        /*
         * Opens this frame's staging slot, and in doing so waits on the submission that
         * last used it — several frames ago, so the wait is free. Both upload paths
         * record into that slot, so it has to happen before either.
         */
        engine.beginChunkUploadFrame();
        lodManager.beginFrame();
        lodManager.processUploads();
        long lodDone = System.nanoTime();
        chunkRenderer.beginFrame();
        chunkRenderer.processUploads();
        long chunkDone = System.nanoTime();
        chunkRenderer.pruneOrphans();
        if (debugRenderer != null) debugRenderer.beginFrame();

        recordStreamingCost(lodDone - start, chunkDone - lodDone);
    }

    /**
     * Keeps the frame's streaming cost, and reports the frames that hurt.
     *
     * <p>Streaming cost is a spike rather than a level: the frames that matter are the
     * ones where crossing a section boundary lands a burst of uploads, and an average
     * over a second hides exactly those. So the peak is kept, and any single frame over
     * the threshold logs its breakdown once — enough to tell whether the time went to
     * the driver, to memory bandwidth, or to waiting on the GPU.
     */
    private void recordStreamingCost(long lodNanos, long chunkNanos) {
        lastLodUploadNanos = lodNanos;
        lastChunkUploadNanos = chunkNanos;
        peakLodUploadNanos = Math.max(peakLodUploadNanos, lodNanos);
        peakChunkUploadNanos = Math.max(peakChunkUploadNanos, chunkNanos);

        long total = lodNanos + chunkNanos;
        if (total >= SLOW_STREAMING_FRAME_NANOS) {
            LOG.warn("Streaming frame {}ms (lod {}ms, chunks {}ms); {}",
                    String.format("%.2f", total / 1e6),
                    String.format("%.2f", lodNanos / 1e6),
                    String.format("%.2f", chunkNanos / 1e6),
                    engine.chunkUploadStats());
        }
    }

    /** @return render-thread ms spent on coarse-section uploads last frame, and the worst so far. */
    public String streamingCostStats() {
        return String.format("lod %.2f/%.2fms  chunks %.2f/%.2fms (last/peak)",
                lastLodUploadNanos / 1e6, peakLodUploadNanos / 1e6,
                lastChunkUploadNanos / 1e6, peakChunkUploadNanos / 1e6);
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
    public void setDebugRenderer(DebugRenderer dr) {
        this.debugRenderer = dr;
        // Feed the LOD-border overlay the live LOD node sections from the chunk renderer.
        dr.setLodSectionSource(chunkRenderer::forEachLodSection);
    }

    /** @return the coarse LOD terrain manager. */
    public LodManager lodManager() {
        return lodManager;
    }

    /**
     * @return the radius, in chunks, the simulation should hold at full detail.
     *         Full-detail chunks cover only the inner LOD-start radius, on both axes
     *         so it matches the LOD ring's inner radius with no vertical seam, and
     *         coarse LOD fills from there out to the render distance. Where the
     *         render distance is at or below the LOD start there is no LOD at all,
     *         and the clamp inside the LOD manager returns the whole render distance.
     */
    public int fullDetailChunks() {
        return lodManager.lodStartChunks();
    }

    /**
     * @return {@code true} when the full-detail volume must tile against the cubic
     *         LOD rings, and so be shaped as an aligned cube rather than the default
     *         ellipsoid. The even LOD start puts the cube faces on the level-1
     *         section grid, so the two abut with no gap and no overlap. False when
     *         the render distance never reaches past full detail, since then nothing
     *         coarser is drawn for it to tile against.
     */
    public boolean lodAlignedFullDetail() {
        return renderDistanceChunks > fullDetailChunks();
    }

    public void cleanup() {
        lodManager.dispose();
        chunkRenderer.dispose();
        LOG.info("Renderer cleaned up");
    }
}
