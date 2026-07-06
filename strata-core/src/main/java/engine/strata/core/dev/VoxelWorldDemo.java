package engine.strata.core.dev;

import engine.strata.core.input.InputSystem;
import engine.strata.core.input.Keybinds;
import engine.strata.core.world.block.Block;
import engine.strata.core.world.block.BlockMaterial;
import engine.strata.core.world.block.Blocks;
import engine.strata.core.world.chunk.ChunkGenerator;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.ChunkPos;
import engine.strata.core.world.mesh.ChunkMeshBuilder;
import engine.strata.core.world.render.ChunkRenderer;
import engine.strata.core.world.render.MaterialRegistry;
import engine.strata.core.util.CoreLogger;
import engine.helios.addon.ShaderPack;
import engine.helios.rendering.HeliosRenderEngine;
import engine.helios.rendering.camera.CameraView;
import engine.helios.rendering.frame.DrawList;
import engine.helios.rendering.frame.FrameContext;
import engine.helios.rendering.light.SceneLighting;
import engine.helios.rendering.loop.GameApplication;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;

import java.util.List;

// ===============================================================
// VoxelWorldDemo
// ===============================================================

/**
 * A walkable voxel-world demo {@link GameApplication} that exercises the full
 * chunk pipeline: storage, threaded generation, threaded meshing, deferred
 * rendering, and the keybind-driven fly camera.
 *
 * <p>Each tick it streams chunks in and out around the camera and drives the
 * camera from input; each frame it uploads any finished meshes, prunes orphans,
 * and submits the visible chunk set to the deferred geometry pass. Generation
 * and meshing run on their own threads, so terrain fills in progressively
 * without stalling the render loop.
 *
 * <p>Controls: WASD to move, space/ctrl to rise/fall, shift to boost, mouse to
 * look, escape to release the cursor.
 */
public final class VoxelWorldDemo implements GameApplication {

    private static final Logger LOG = CoreLogger.get(VoxelWorldDemo.class);

    private final InputSystem input;
    private final FlyCamera camera;

    private final ChunkManager chunkManager = new ChunkManager();
    private final MaterialRegistry materials = new MaterialRegistry();
    private final ChunkGenerator generator;
    private final ChunkMeshBuilder meshBuilder;
    private ChunkRenderer chunkRenderer;

    private final SceneLighting lighting = new SceneLighting();

    private int streamCooldown = 0;
    private int lastCenterChunkX = Integer.MIN_VALUE;
    private int lastCenterChunkZ = Integer.MIN_VALUE;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param input the input system attached to the engine window.
     * @param seed  the world generation seed.
     */
    public VoxelWorldDemo(InputSystem input, long seed) {
        this.input = input;
        this.camera = new FlyCamera(input);
        this.generator = new ChunkGenerator(chunkManager, seed);
        registerBlockMaterials();
        this.meshBuilder = new ChunkMeshBuilder(chunkManager, materials);
    }

    /**
     * Walks every registered block and registers each of its six face materials
     * with the material registry, assigning the stable indices the mesher writes
     * into vertices and the shader looks up. Registering before meshing starts
     * guarantees every face resolves to a valid index.
     */
    private void registerBlockMaterials() {
        for (Block block : Blocks.all()) {
            BlockMaterial material = block.material();
            if (material == null) {
                continue;
            }
            for (int face = 0; face < BlockMaterial.FACE_COUNT; face++) {
                materials.register(material.face(face));
            }
        }
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    @Override
    public void onStart(HeliosRenderEngine engine) {
        LOG.info("[VoxelDemo] - Start - Building world and starting worker threads");
        engine.useShaderPack(ShaderPack.DEFAULT);

        chunkManager.setRenderDistance(8);
        this.chunkRenderer = new ChunkRenderer(chunkManager, meshBuilder, engine);

        /*
         * Resolve every registered material's textures to bindless slots and
         * upload the packed records. Done after the shader pack is active (so the
         * backend and its bindless table exist) and before any chunk is meshed or
         * drawn, so material indices in vertices are valid on the very first frame.
         */
        materials.bake(engine);

        lighting.setAmbient(0.14f, 0.15f, 0.18f);
        lighting.setSun(new SceneLighting.DirectionalLight(
                new Vector3f(-0.45f, -0.8f, -0.35f),
                new Vector3f(1.0f, 0.96f, 0.88f),
                3.2f));
        lighting.setExposure(1.0f);

        generator.start();
        meshBuilder.start();

        input.setCursorCaptured(true);
        streamChunks(true);
    }

    @Override
    public void onTick(float tickSeconds) {
        input.tick();

        if (Keybinds.RELEASE_CURSOR.isJustPressedTick()) {
            input.setCursorCaptured(!input.isCursorCaptured());
        }

        camera.onTick(tickSeconds);

        if (--streamCooldown <= 0) {
            streamCooldown = 10;
            streamChunks(false);
        }
        requestDirtyMeshes();
    }

    @Override
    public void onPreFrame(HeliosRenderEngine engine) {
        /*
         * All GPU resource mutation happens here, before the frame's command
         * buffer is recorded and submitted: retire meshes whose in-flight window
         * has passed, upload freshly-meshed chunks, and drop meshes for unloaded
         * chunks. Doing this inside onFrame interleaved transfers with the frame
         * submission and caused device loss.
         */
        chunkRenderer.beginFrame();
        chunkRenderer.processUploads();
        chunkRenderer.pruneOrphans();
    }

    @Override
    public void onFrame(FrameContext frame, DrawList draws) {
        input.update();
        camera.onFrame();
        chunkRenderer.submit(draws);
    }

    @Override
    public void onStop() {
        LOG.info("[VoxelDemo] - Stop - Stopping workers and releasing meshes");
        generator.stop();
        meshBuilder.stop();
        if (chunkRenderer != null) {
            chunkRenderer.dispose();
        }
        chunkManager.clear();
    }

    // ===============================================================
    // Frame Inputs
    // ===============================================================

    @Override
    public CameraView camera() {
        return camera.view();
    }

    @Override
    public SceneLighting lighting() {
        return lighting;
    }

    // ===============================================================
    // Streaming
    // ===============================================================

    /**
     * Requests generation of chunks entering range and unloads chunks that have
     * left it. Skips work when the camera has not crossed a chunk boundary,
     * unless {@code force} is set (initial fill).
     */
    private void streamChunks(boolean force) {
        Vector3f pos = camera.position();
        int centerX = Math.floorDiv((int) Math.floor(pos.x), 32);
        int centerZ = Math.floorDiv((int) Math.floor(pos.z), 32);

        if (!force && centerX == lastCenterChunkX && centerZ == lastCenterChunkZ) {
            return;
        }
        lastCenterChunkX = centerX;
        lastCenterChunkZ = centerZ;

        for (ChunkPos toLoad : chunkManager.chunksToLoad(pos.x, pos.z)) {
            generator.requestGeneration(toLoad.x(), toLoad.z());
        }

        List<ChunkPos> toUnload = chunkManager.chunksToUnload(pos.x, pos.z);
        for (ChunkPos pos2 : toUnload) {
            chunkManager.removeChunk(pos2.x(), pos2.z());
        }
    }

    /**
     * Queues remeshing for any generated chunk flagged dirty by generation or a
     * neighbour change.
     */
    private void requestDirtyMeshes() {
        for (var chunk : chunkManager.allChunks()) {
            if (chunk.isGenerated() && chunk.needsRemesh()) {
                meshBuilder.requestMesh(new ChunkPos(chunk.chunkX(), chunk.chunkZ()));
            }
        }
    }
}
