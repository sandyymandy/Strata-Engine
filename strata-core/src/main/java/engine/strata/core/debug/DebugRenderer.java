package engine.strata.core.debug;

import engine.helios.physics.PhysicsManager;
import engine.helios.physics.dynamic.DynamicBody;
import engine.helios.physics.entity.EntityBody;
import engine.strata.core.item.ItemStack;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.strata.api.registry.Identifier;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.math.AABB;
import engine.strata.core.world.block.FaceMaterial;
import engine.strata.core.world.chunk.Chunk;
import engine.strata.core.world.chunk.ChunkManager;
import engine.strata.core.world.chunk.Region;
import engine.strata.core.world.render.MaterialRegistry;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;

// ===============================================================
// DebugRenderer
// ===============================================================

/**
 * Builds and submits wireframe debug geometry into the {@code DEBUG}
 * pipeline stage each frame for whichever overlays are active.
 *
 * <h3>Overlays (toggle with {@link #toggle(String)})</h3>
 * <ul>
 *   <li>{@link #CHUNK_BORDERS}   — bright-green wireframe per loaded chunk.</li>
 *   <li>{@link #REGION_BORDERS}  — bright-yellow wireframe per culling region.</li>
 *   <li>{@link #COLLISION_BOXES} — bright-cyan wireframe for Jolt terrain shapes.</li>
 * </ul>
 *
 * <p>Materials are {@link FaceMaterial}s registered in the engine's
 * {@link MaterialRegistry} and baked into the bindless SSBO just like block
 * materials. Each wire quad encodes the pre-baked material index in its
 * vertex colour-x slot so the G-buffer geometry pass looks it up correctly.
 * Call {@link #initMaterials(MaterialRegistry, HeliosRenderEngine)} once
 * during {@code bakeMaterials()} before calling {@code engine.uploadMaterials}.
 */
public final class DebugRenderer {

    private static final Logger LOG = CoreLogger.get(DebugRenderer.class);

    // ── Overlay IDs ───────────────────────────────────────────────────────────

    public static final String CHUNK_BORDERS   = "debug_chunk_borders";
    public static final String REGION_BORDERS  = "debug_region_borders";
    public static final String COLLISION_BOXES = "debug_collision";

    // ── Wire half-width in world units ────────────────────────────────────────

    private static final float H = 0.015f;

    // ── Overlay enable flags ──────────────────────────────────────────────────

    private boolean showChunkBorders  = false;
    private boolean showRegionBorders = false;
    private boolean showCollision     = false;

    // ── Dependencies ──────────────────────────────────────────────────────────

    private final HeliosRenderEngine engine;
    private ChunkManager chunkManager;      // set lazily via setChunkManager after World exists
    private PhysicsManager physicsManager;

    // ── Material indices (set by initMaterials) ───────────────────────────────

    private int chunkBorderMatIdx  = 0;
    private int regionBorderMatIdx = 0;
    private int collisionMatIdx    = 0;

    // ── Cached GPU meshes ─────────────────────────────────────────────────────

    private GpuMesh chunkBorderMesh;
    private GpuMesh regionBorderMesh;
    private GpuMesh collisionMesh;

    /**
     * Meshes replaced recently, disposed after enough frames have passed that
     * the GPU is guaranteed to have finished reading them. Freeing a debug mesh
     * the instant it is replaced can release a GPU buffer that an in-flight
     * frame's command buffer is still reading, which crashes the device
     * (VK_ERROR_DEVICE_LOST). Each orphan carries a countdown; it is freed when
     * the countdown reaches zero, i.e. after {@link #ORPHAN_FRAMES} frames.
     */
    private record Orphan(GpuMesh mesh, int framesLeft) {}
    private final java.util.List<Orphan> orphans = new java.util.ArrayList<>();

    /** Frames to keep a replaced mesh alive (must exceed frames-in-flight). */
    private static final int ORPHAN_FRAMES = 3;

    private boolean chunkBordersDirty  = true;
    private int lastCollisionRevision = -1;
    private int frameCounter = 0; // monotonic, forces collision mesh rebuild every frame while overlay active
    private boolean regionBordersDirty = true;

    // ── Scratch builders ──────────────────────────────────────────────────────

    private final FloatList verts   = new FloatList();
    private final IntList   indices = new IntList();

    private static final Matrix4f IDENTITY = new Matrix4f().identity();

    // ===============================================================
    // Construction
    // ===============================================================

    public DebugRenderer(HeliosRenderEngine engine, ChunkManager chunkManager) {
        this.engine       = engine;
        this.chunkManager = chunkManager; // may be null until setChunkManager() is called
        LOG.info("[DebugRenderer] - Init - Debug renderer ready");
    }

    // ===============================================================
    // Material registration
    // ===============================================================

    /**
     * Registers the three debug overlay materials in the shared
     * {@link MaterialRegistry} so they are baked into the bindless material
     * SSBO alongside block materials. Must be called before
     * {@link MaterialRegistry#bake(HeliosRenderEngine)}.
     *
     * <p>Each material uses a 1×1 solid-colour albedo texture with a very high
     * emissive factor so the overlays are bright and unaffected by scene lighting.
     */
    public void initMaterials(MaterialRegistry materials, HeliosRenderEngine engine) {
        FaceMaterial greenMat = new FaceMaterial.Builder(
                Identifier.of(Identifier.ENGINE_NAMESPACE, "textures/debug/debug_green"))
                .emissive(FaceMaterial.Channel.constant(12.0f))
                .roughness(FaceMaterial.Channel.constant(1.0f))
                .build();

        FaceMaterial yellowMat = new FaceMaterial.Builder(
                Identifier.of(Identifier.ENGINE_NAMESPACE, "textures/debug/debug_yellow"))
                .emissive(FaceMaterial.Channel.constant(12.0f))
                .roughness(FaceMaterial.Channel.constant(1.0f))
                .build();

        FaceMaterial cyanMat = new FaceMaterial.Builder(
                Identifier.of(Identifier.ENGINE_NAMESPACE, "textures/debug/debug_cyan"))
                .emissive(FaceMaterial.Channel.constant(12.0f))
                .roughness(FaceMaterial.Channel.constant(1.0f))
                .build();

        chunkBorderMatIdx  = materials.register(greenMat);
        regionBorderMatIdx = materials.register(yellowMat);
        collisionMatIdx    = materials.register(cyanMat);

        LOG.info("[DebugRenderer] - Materials - Registered debug materials (indices {},{},{})",
                chunkBorderMatIdx, regionBorderMatIdx, collisionMatIdx);
    }

    // ===============================================================
    // Overlay Toggle API
    // ===============================================================

    public void toggle(String overlayId) {
        switch (overlayId) {
            case CHUNK_BORDERS   -> { showChunkBorders  = !showChunkBorders;  chunkBordersDirty  = true; }
            case REGION_BORDERS  -> { showRegionBorders = !showRegionBorders; regionBordersDirty = true; }
            case COLLISION_BOXES -> { showCollision = !showCollision; lastCollisionRevision = -1; }
            default              -> LOG.warn("[DebugRenderer] - Unknown overlay '{}'", overlayId);
        }
        LOG.info("[DebugRenderer] - Toggle - '{}' → {}", overlayId, isActive(overlayId) ? "ON" : "OFF");
    }

    public boolean isActive(String overlayId) {
        return switch (overlayId) {
            case CHUNK_BORDERS   -> showChunkBorders;
            case REGION_BORDERS  -> showRegionBorders;
            case COLLISION_BOXES -> showCollision;
            default              -> false;
        };
    }

    public void setPhysicsManager(PhysicsManager physicsManager) {
        this.physicsManager = physicsManager;
    }

    public void setChunkManager(ChunkManager chunkManager) {
        this.chunkManager = chunkManager;
        chunkBordersDirty  = true;
        regionBordersDirty = true;
    }

    // ===============================================================
    // Frame Lifecycle — MUST call beginFrame BEFORE renderFrame
    // ===============================================================

    /**
     * Rebuilds dirty overlay meshes and uploads them. Call on the render thread
     * <em>outside</em> {@code renderFrame}'s command-buffer window (alongside
     * {@link engine.strata.core.world.render.ChunkRenderer#processUploads()}).
     *
     * <p>{@link engine.helios.rendering.rendering.HeliosRenderEngine#uploadMesh}
     * submits its own Vulkan transfer command. If called inside an open
     * command buffer (i.e. from within the {@code GeometrySubmitter} callback)
     * it creates a queue conflict that crashes the device.
     */
    public void beginFrame() {
        // Age out orphaned meshes; dispose those the GPU is guaranteed done with.
        if (!orphans.isEmpty()) {
            java.util.List<Orphan> aged = new java.util.ArrayList<>(orphans.size());
            for (Orphan o : orphans) {
                if (o.framesLeft() <= 1) {
                    o.mesh().dispose();
                } else {
                    aged.add(new Orphan(o.mesh(), o.framesLeft() - 1));
                }
            }
            orphans.clear();
            orphans.addAll(aged);
        }

        if (showChunkBorders && chunkBordersDirty) {
            chunkBorderMesh   = rebuildChunkBorders(chunkBorderMesh);
            chunkBordersDirty = false;
        }
        if (showRegionBorders && regionBordersDirty) {
            regionBorderMesh   = rebuildRegionBorders(regionBorderMesh);
            regionBordersDirty = false;
        }
        if (showCollision) {
            /*
             * Only rebuild the collision overlay when the physics collision
             * geometry actually changes (tracked by a revision counter that
             * bumps when sections are created/swapped/removed). Rebuilding and
             * re-uploading this large mesh every frame was the cause of the
             * ~180→80 fps drop; now a static view costs nothing per frame.
             */
            int rev = ++frameCounter; // rebuild every frame: items move, so cached mesh goes stale
            if (collisionMesh == null || rev != lastCollisionRevision) {
                collisionMesh = rebuildCollision(collisionMesh);
                lastCollisionRevision = rev;
            }
        }
    }

    // ===============================================================
    // Frame Submission — draw only, never upload
    // ===============================================================

    /** Submits pre-built overlay meshes into the draw list. No GPU uploads here. */
    public void submit(DrawList draws) {
        if (showChunkBorders  && chunkBorderMesh  != null) draws.draw(chunkBorderMesh,  null, IDENTITY);
        if (showRegionBorders && regionBorderMesh != null) draws.draw(regionBorderMesh, null, IDENTITY);
        if (showCollision     && collisionMesh    != null) draws.draw(collisionMesh,    null, IDENTITY);
    }

    // ===============================================================
    // Mesh Rebuilds — CPU fill + GPU upload (must be outside renderFrame)
    // ===============================================================

    private GpuMesh rebuildChunkBorders(GpuMesh old) {
        verts.clear(); indices.clear();
        if (chunkManager != null) {
            for (Chunk chunk : chunkManager.getAllChunks()) {
                if (!chunk.isGenerated()) continue;
                float x0 = chunk.getChunkX() * (float) Chunk.SIZE;
                float y0 = chunk.getChunkY() * (float) Chunk.SIZE;
                float z0 = chunk.getChunkZ() * (float) Chunk.SIZE;
                addWireBox(x0, y0, z0,
                        x0 + Chunk.SIZE, y0 + Chunk.SIZE, z0 + Chunk.SIZE, chunkBorderMatIdx);
            }
        }
        return upload(old);
    }

    private GpuMesh rebuildRegionBorders(GpuMesh old) {
        verts.clear(); indices.clear();
        if (chunkManager != null) {
            for (Region region : chunkManager.getAllRegions()) {
                float[] bb = region.getAABB();
                addWireBox(bb[0], bb[1], bb[2], bb[3], bb[4], bb[5], regionBorderMatIdx);
            }
        }
        return upload(old);
    }

    /** Outward inflation for collision wireframes so they sit just off block faces. */
    private static final float COLLISION_INFLATE = 0.012f;

    private GpuMesh rebuildCollision(GpuMesh old) {
        verts.clear(); indices.clear();

        if (physicsManager == null) {
            return upload(old);
        }

        float e = COLLISION_INFLATE;

        /*
         * Dynamic bodies — dropped items, props.
         * Rendered slightly larger (more inflation) so they are easy to spot
         * even when resting flat on a block.
         */
        float ie = e + 0.04f;
        for (DynamicBody body : physicsManager.getDynamicBodies().getAll()) {
            engine.strata.core.util.math.AABB aabb = body.getWorldAABB();
            addWireBox(
                    (float) aabb.getMin().getX() - ie,
                    (float) aabb.getMin().getY() - ie,
                    (float) aabb.getMin().getZ() - ie,
                    (float) aabb.getMax().getX() + ie,
                    (float) aabb.getMax().getY() + ie,
                    (float) aabb.getMax().getZ() + ie,
                    collisionMatIdx);
        }

        /*
         * Entity bodies (living entities) — show their swept AABB so it is
         * easy to verify step-up, ground probe, and surface friction behaviour.
         */
        for (EntityBody entity : physicsManager.getEntityBodies()) {
            double px = entity.getPosX();
            double py = entity.getPosY();
            double pz = entity.getPosZ();
            double hw = entity.getHalfW();
            double hd = entity.getHalfD();
            double ht = entity.getHeight();
            addWireBox(
                    (float)(px - hw) - e, (float) py - e, (float)(pz - hd) - e,
                    (float)(px + hw) + e, (float)(py + ht) + e, (float)(pz + hd) + e,
                    collisionMatIdx);
        }

        return upload(old);
    }

    // ===============================================================
    // Wire-box geometry — 12 edges as thin flat quads
    // ===============================================================

    private void addWireBox(float x0, float y0, float z0,
                            float x1, float y1, float z1, int matIdx) {
        edgeY(x0, z0, y0, y1, matIdx); edgeY(x1, z0, y0, y1, matIdx);
        edgeY(x0, z1, y0, y1, matIdx); edgeY(x1, z1, y0, y1, matIdx);
        edgeX(y0, z0, x0, x1, matIdx); edgeX(y1, z0, x0, x1, matIdx);
        edgeX(y0, z1, x0, x1, matIdx); edgeX(y1, z1, x0, x1, matIdx);
        edgeZ(x0, y0, z0, z1, matIdx); edgeZ(x1, y0, z0, z1, matIdx);
        edgeZ(x0, y1, z0, z1, matIdx); edgeZ(x1, y1, z0, z1, matIdx);
    }

    private void edgeY(float x, float z, float y0, float y1, int m) {
        quad(x-H,y0,z,  x+H,y0,z,  x+H,y1,z,  x-H,y1,z,  0,0,1,  m);
        quad(x+H,y0,z,  x-H,y0,z,  x-H,y1,z,  x+H,y1,z,  0,0,-1, m);
    }

    private void edgeX(float y, float z, float x0, float x1, int m) {
        quad(x0,y-H,z,  x1,y-H,z,  x1,y+H,z,  x0,y+H,z,  0,0,1,  m);
        quad(x0,y+H,z,  x1,y+H,z,  x1,y-H,z,  x0,y-H,z,  0,0,-1, m);
    }

    private void edgeZ(float x, float y, float z0, float z1, int m) {
        quad(x,y-H,z0,  x,y-H,z1,  x,y+H,z1,  x,y+H,z0,  1,0,0,  m);
        quad(x,y+H,z0,  x,y+H,z1,  x,y-H,z1,  x,y-H,z0,  -1,0,0, m);
    }

    private void quad(float x0,float y0,float z0,
                      float x1,float y1,float z1,
                      float x2,float y2,float z2,
                      float x3,float y3,float z3,
                      float nx,float ny,float nz, int matIdx) {
        int base = verts.size() / VertexLayout.FLOATS_PER_VERTEX;
        vert(x0,y0,z0, nx,ny,nz, 0,0, matIdx);
        vert(x1,y1,z1, nx,ny,nz, 1,0, matIdx);
        vert(x2,y2,z2, nx,ny,nz, 1,1, matIdx);
        vert(x3,y3,z3, nx,ny,nz, 0,1, matIdx);
        indices.add(base); indices.add(base+1); indices.add(base+2);
        indices.add(base); indices.add(base+2); indices.add(base+3);
    }

    private void vert(float x,float y,float z, float nx,float ny,float nz,
                      float u,float v, int matIdx) {
        // Compact VertexLayout: pos(3) normal(3) uv(2) material(1) — 9 floats.
        // The vertex shader reconstructs the tangent, so none is emitted here.
        verts.add(x);  verts.add(y);  verts.add(z);
        verts.add(nx); verts.add(ny); verts.add(nz);
        verts.add(u);  verts.add(v);
        verts.add((float) matIdx);
    }

    // ===============================================================
    // GPU Upload
    // ===============================================================

    private GpuMesh upload(GpuMesh old) {
        // Defer disposal of the replaced mesh (see 'orphans' / ORPHAN_FRAMES).
        if (old != null) orphans.add(new Orphan(old, ORPHAN_FRAMES));
        int vc = verts.size() / VertexLayout.FLOATS_PER_VERTEX;
        if (vc == 0) return null;

        float[] va = verts.toArray();
        int[]   ia = indices.toArray();

        ByteBuffer vb = MemoryUtil.memAlloc(va.length * Float.BYTES);
        for (float f : va) vb.putFloat(f);
        vb.flip();

        ByteBuffer ib = null;
        if (ia.length > 0) {
            ib = MemoryUtil.memAlloc(ia.length * Integer.BYTES);
            for (int i : ia) ib.putInt(i);
            ib.flip();
        }

        try {
            return engine.uploadMesh(new MeshData(vb, ib, vc, ia.length));
        } finally {
            MemoryUtil.memFree(vb);
            if (ib != null) MemoryUtil.memFree(ib);
        }
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    public void dispose() {
        if (chunkBorderMesh  != null) chunkBorderMesh.dispose();
        if (regionBorderMesh != null) regionBorderMesh.dispose();
        if (collisionMesh    != null) collisionMesh.dispose();
        for (Orphan o : orphans) o.mesh().dispose();
        orphans.clear();
    }

    // ===============================================================
    // Scratch collections
    // ===============================================================

    private static final class FloatList {
        private float[] arr = new float[1 << 16]; private int size;
        void clear()  { size = 0; }
        void add(float v) { if (size==arr.length) arr=Arrays.copyOf(arr,arr.length*2); arr[size++]=v; }
        int size()    { return size; }
        float[] toArray() { return Arrays.copyOf(arr, size); }
    }

    private static final class IntList {
        private int[] arr = new int[1 << 15]; private int size;
        void clear()  { size = 0; }
        void add(int v) { if (size==arr.length) arr=Arrays.copyOf(arr,arr.length*2); arr[size++]=v; }
        int[] toArray() { return Arrays.copyOf(arr, size); }
    }
}
