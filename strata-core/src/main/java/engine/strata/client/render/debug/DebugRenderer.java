package engine.strata.client.render.debug;

import engine.helios.physics.PhysicsManager;
import engine.helios.physics.dynamic.DynamicBody;
import engine.helios.physics.entity.EntityBody;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.frame.DrawList;
import engine.helios.rendering.rendering.mesh.GpuMesh;
import engine.helios.rendering.rendering.mesh.MeshData;
import engine.helios.rendering.rendering.mesh.VertexLayout;
import engine.strata.api.registry.Identifier;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.math.AABB;
import engine.strata.common.world.block.FaceMaterial;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.Region;
import engine.strata.client.render.MaterialRegistry;
import engine.strata.client.render.chunk.ChunkRenderer;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Builds and submits wireframe debug geometry into the {@code DEBUG} pipeline stage each
 * frame, for whichever overlays {@link #toggle(String)} has turned on.
 *
 * <p>Its materials are ordinary {@link FaceMaterial}s in the {@link MaterialRegistry},
 * baked into the bindless table like a block's, and each wire quad carries its material
 * index the same way block geometry does — so the G-buffer pass needs no special case.
 *
 * <p>{@link #initMaterials(MaterialRegistry, HeliosRenderEngine)} must run during
 * {@code bakeMaterials()}, before the materials are uploaded.
 */
public final class DebugRenderer {

    private static final Logger LOG = CoreLogger.get(DebugRenderer.class);

    // ── Overlay IDs ───────────────────────────────────────────────────────────

    public static final String CHUNK_BORDERS   = "debug_chunk_borders";
    public static final String REGION_BORDERS  = "debug_region_borders";
    public static final String COLLISION_BOXES = "debug_collision";
    public static final String FRUSTUM         = "debug_frustum";
    public static final String LOD_BORDERS     = "debug_lod_borders";

    /** LOD detail levels (0..MAX_LEVEL), each drawn in its own border colour. */
    private static final int LOD_LEVELS = 5;

    // ── Wire half-width in world units ────────────────────────────────────────

    private static final float H = 0.015f;

    // ── Overlay enable flags ──────────────────────────────────────────────────

    private boolean showChunkBorders  = false;
    private boolean showRegionBorders = false;
    private boolean showCollision     = false;
    private boolean showFrustum       = false;
    private boolean showLodBorders    = false;

    // ── Dependencies ──────────────────────────────────────────────────────────

    private final HeliosRenderEngine engine;
    private ChunkManager chunkManager;      // set lazily via setChunkManager after World exists
    private PhysicsManager physicsManager;

    /** Supplies the live LOD node sections to outline; set by the master renderer. */
    private Consumer<ChunkRenderer.LodSectionVisitor> lodSectionSource;

    // ── Material indices (set by initMaterials) ───────────────────────────────

    private int chunkBorderMatIdx  = 0;
    private int regionBorderMatIdx = 0;
    private int collisionMatIdx    = 0;
    private int frustumMatIdx      = 0;

    /** One border-colour material index per LOD level (0=finest .. MAX=coarsest). */
    private final int[] lodLevelMatIdx = new int[LOD_LEVELS];

    // ── Cached GPU meshes ─────────────────────────────────────────────────────

    private GpuMesh chunkBorderMesh;
    private GpuMesh regionBorderMesh;
    private GpuMesh collisionMesh;
    private GpuMesh frustumMesh;
    private GpuMesh frustumFacesMesh;
    private GpuMesh lodBorderMesh;

    /** The eight frozen-frustum corners (24 floats) to draw, or {@code null} for none. */
    private float[] frustumCorners;
    private boolean frustumDirty = true;

    /**
     * Meshes replaced recently, each carrying a countdown and freed when it reaches zero.
     * Freeing one the instant it is replaced can release a GPU buffer an in-flight frame's
     * command buffer is still reading, which loses the device.
     */
    private record Orphan(GpuMesh mesh, int framesLeft) {}
    private final List<Orphan> orphans = new ArrayList<>();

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
        LOG.info("Debug renderer ready");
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

        FaceMaterial whiteMat = new FaceMaterial.Builder(
                Identifier.of(Identifier.ENGINE_NAMESPACE, "textures/debug/debug_white"))
                .emissive(FaceMaterial.Channel.constant(12.0f))
                .roughness(FaceMaterial.Channel.constant(1.0f))
                .build();

        chunkBorderMatIdx  = materials.register(greenMat);
        regionBorderMatIdx = materials.register(yellowMat);
        collisionMatIdx    = materials.register(cyanMat);
        frustumMatIdx      = materials.register(whiteMat);

        // One distinct colour per LOD level, warming with coarseness:
        // 0 green (finest chunks), 1 cyan, 2 yellow, 3 orange, 4 red (coarsest).
        String[] lodTextures = {
                "textures/debug/debug_green",
                "textures/debug/debug_cyan",
                "textures/debug/debug_yellow",
                "textures/debug/debug_orange",
                "textures/debug/debug_red",
        };
        for (int level = 0; level < LOD_LEVELS; level++) {
            FaceMaterial mat = new FaceMaterial.Builder(
                    Identifier.of(Identifier.ENGINE_NAMESPACE, lodTextures[level]))
                    .emissive(FaceMaterial.Channel.constant(12.0f))
                    .roughness(FaceMaterial.Channel.constant(1.0f))
                    .build();
            lodLevelMatIdx[level] = materials.register(mat);
        }

        LOG.info("Registered debug materials (indices {},{},{},{}; lod {})",
                chunkBorderMatIdx, regionBorderMatIdx, collisionMatIdx, frustumMatIdx,
                Arrays.toString(lodLevelMatIdx));
    }

    // ===============================================================
    // Overlay Toggle API
    // ===============================================================

    public void toggle(String overlayId) {
        switch (overlayId) {
            case CHUNK_BORDERS   -> { showChunkBorders  = !showChunkBorders;  chunkBordersDirty  = true; }
            case REGION_BORDERS  -> { showRegionBorders = !showRegionBorders; regionBordersDirty = true; }
            case COLLISION_BOXES -> { showCollision = !showCollision; lastCollisionRevision = -1; }
            case FRUSTUM         -> { showFrustum = !showFrustum; frustumDirty = true; }
            case LOD_BORDERS     -> showLodBorders = !showLodBorders;
            default              -> LOG.warn("Unknown overlay '{}'", overlayId);
        }
        LOG.info("'{}' → {}", overlayId, isActive(overlayId) ? "ON" : "OFF");
    }

    public boolean isActive(String overlayId) {
        return switch (overlayId) {
            case CHUNK_BORDERS   -> showChunkBorders;
            case REGION_BORDERS  -> showRegionBorders;
            case COLLISION_BOXES -> showCollision;
            case FRUSTUM         -> showFrustum;
            case LOD_BORDERS     -> showLodBorders;
            default              -> false;
        };
    }

    /**
     * Supplies the source of live LOD node sections to outline. Called once when the
     * renderer is wired; the overlay iterates it each frame while active.
     */
    public void setLodSectionSource(Consumer<ChunkRenderer.LodSectionVisitor> source) {
        this.lodSectionSource = source;
    }

    /**
     * Enables or disables the frozen-frustum overlay. Driven by the cull-freeze
     * keybind so freezing shows the frustum and unfreezing hides it.
     *
     * @param show whether to draw the frozen frustum wireframe.
     */
    public void setShowFrustum(boolean show) {
        if (showFrustum != show) {
            showFrustum = show;
            frustumDirty = true;
        }
    }

    /**
     * Supplies the eight world-space corners (24 floats) of the frozen frustum to
     * draw, or {@code null} to draw none. Rebuilds only when the corners change.
     *
     * @param corners the 24-float corner array, or {@code null}.
     */
    public void setFrustumCorners(float[] corners) {
        this.frustumCorners = corners;
        this.frustumDirty = true;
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
     * Rebuilds dirty overlay meshes and uploads them.
     *
     * <p><b>Render thread, and outside {@code renderFrame}'s command-buffer window</b> —
     * alongside {@link ChunkRenderer#processUploads()}. {@link HeliosRenderEngine#uploadMesh}
     * submits its own Vulkan transfer command, and doing that inside an open command buffer
     * is a queue conflict that crashes the device.
     */
    public void beginFrame() {
        if (!orphans.isEmpty()) {
            List<Orphan> aged = new ArrayList<>(orphans.size());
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
        if (showFrustum && frustumDirty) {
            frustumMesh = rebuildFrustum(frustumMesh);
            frustumFacesMesh = rebuildFrustumFaces(frustumFacesMesh);
            frustumDirty = false;
        }
        if (showLodBorders) {
            // LOD sections change as the camera moves and the tree refines, so this
            // rebuilds every frame while active (like the collision overlay).
            lodBorderMesh = rebuildLodBorders(lodBorderMesh);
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
        if (showFrustum       && frustumMesh      != null) draws.draw(frustumMesh,      null, IDENTITY);
        if (showLodBorders    && lodBorderMesh    != null) draws.draw(lodBorderMesh,    null, IDENTITY);
        // Translucent frustum side faces so intersections with terrain read clearly.
        if (showFrustum       && frustumFacesMesh != null) {
            draws.drawTransparent(frustumFacesMesh, 0.30f, 0.62f, 1.0f, 0.16f);
        }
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

    /**
     * Rebuilds the LOD-border overlay: a wire box around each live LOD node's
     * section, coloured by the node's detail level (finest to coarsest). A node at
     * level {@code L} spans {@code 32·2^L} blocks, so its box is its world extent.
     * With the current flat integration every node is level 0 (chunk-sized, green);
     * once the octree drives coarser levels they appear in their own colours.
     */
    private GpuMesh rebuildLodBorders(GpuMesh old) {
        verts.clear(); indices.clear();
        if (lodSectionSource != null) {
            lodSectionSource.accept((level, sx, sy, sz) -> {
                int span = Chunk.SIZE << level;
                float x0 = (float) sx * span;
                float y0 = (float) sy * span;
                float z0 = (float) sz * span;
                int mat = lodLevelMatIdx[Math.max(0, Math.min(LOD_LEVELS - 1, level))];
                addWireBox(x0, y0, z0, x0 + span, y0 + span, z0 + span, mat);
            });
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
            AABB aabb = body.getWorldAABB();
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

    /**
     * Rebuilds the frozen-frustum wireframe from the eight stored corners: the
     * four near-plane edges, four far-plane edges, and four connecting edges.
     */
    private GpuMesh rebuildFrustum(GpuMesh old) {
        verts.clear(); indices.clear();
        float[] c = frustumCorners;
        if (c != null && c.length >= 24) {
            // Corner index bit layout (matches Camera#frozenFrustumCorners):
            // bit0 = +X, bit1 = +Y, bit2 = near. Near face = indices 4..7, far = 0..3.
            int[][] edges = {
                    {4, 5}, {5, 7}, {7, 6}, {6, 4},   // near quad
                    {0, 1}, {1, 3}, {3, 2}, {2, 0},   // far quad
                    {4, 0}, {5, 1}, {6, 2}, {7, 3}    // connectors
            };
            for (int[] e : edges) {
                int a = e[0] * 3;
                int b = e[1] * 3;
                addLine(c[a], c[a + 1], c[a + 2], c[b], c[b + 1], c[b + 2], frustumMatIdx);
            }
        }
        return upload(old);
    }

    /**
     * Rebuilds the translucent frustum side faces (top, bottom, left, right) as
     * filled quads spanning from the near apex to the far plane. The near and far
     * caps are omitted so the volume stays open and its intersection with terrain
     * reads as a clean band rather than a wall. Drawn by the transparent overlay
     * pass, which colours and blends it.
     */
    private GpuMesh rebuildFrustumFaces(GpuMesh old) {
        verts.clear(); indices.clear();
        float[] c = frustumCorners;
        if (c != null && c.length >= 24) {
            // Corner bit layout: bit0 = +X, bit1 = +Y, bit2 = near.
            int[][] faces = {
                    {0, 2, 6, 4},   // left   (x-)
                    {1, 5, 7, 3},   // right  (x+)
                    {0, 4, 5, 1},   // bottom (y-)
                    {2, 3, 7, 6}    // top    (y+)
            };
            for (int[] f : faces) {
                int a = f[0] * 3, b = f[1] * 3, d = f[2] * 3, e = f[3] * 3;
                quad(c[a], c[a + 1], c[a + 2], c[b], c[b + 1], c[b + 2],
                        c[d], c[d + 1], c[d + 2], c[e], c[e + 1], c[e + 2],
                        0.0f, 1.0f, 0.0f, 0);
            }
        }
        return upload(old);
    }

    // ===============================================================
    // Wire-box geometry — 12 edges as crossed thin quads
    // ===============================================================

    /**
     * Emits the 12 edges of an axis-aligned box as crossed thin quads (via
     * {@link #addLine}), so the outline keeps a consistent thickness and stays
     * visible from any viewing angle rather than vanishing edge-on.
     */
    private void addWireBox(float x0, float y0, float z0,
                            float x1, float y1, float z1, int m) {
        // Bottom rectangle (y0).
        addLine(x0, y0, z0, x1, y0, z0, m);
        addLine(x1, y0, z0, x1, y0, z1, m);
        addLine(x1, y0, z1, x0, y0, z1, m);
        addLine(x0, y0, z1, x0, y0, z0, m);
        // Top rectangle (y1).
        addLine(x0, y1, z0, x1, y1, z0, m);
        addLine(x1, y1, z0, x1, y1, z1, m);
        addLine(x1, y1, z1, x0, y1, z1, m);
        addLine(x0, y1, z1, x0, y1, z0, m);
        // Vertical pillars.
        addLine(x0, y0, z0, x0, y1, z0, m);
        addLine(x1, y0, z0, x1, y1, z0, m);
        addLine(x1, y0, z1, x1, y1, z1, m);
        addLine(x0, y0, z1, x0, y1, z1, m);
    }

    /**
     * Emits a thin line between two arbitrary world points as a pair of crossed
     * quads, so the edge stays visible from any viewing angle. Back-face culling
     * is off in the geometry pipeline, so one quad per plane suffices.
     */
    private void addLine(float ax, float ay, float az,
                         float bx, float by, float bz, int m) {
        float dx = bx - ax, dy = by - ay, dz = bz - az;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0e-6f) {
            return;
        }
        dx /= len; dy /= len; dz /= len;

        // A reference axis not parallel to the segment, for the first perpendicular.
        float rx = Math.abs(dy) > 0.9f ? 1.0f : 0.0f;
        float ry = Math.abs(dy) > 0.9f ? 0.0f : 1.0f;
        float rz = 0.0f;

        // side = normalize(dir x ref) * H
        float sx = dy * rz - dz * ry;
        float sy = dz * rx - dx * rz;
        float sz = dx * ry - dy * rx;
        float sl = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        sx = sx / sl * H; sy = sy / sl * H; sz = sz / sl * H;

        // up = normalize(dir x side) * H
        float ux = dy * sz - dz * sy;
        float uy = dz * sx - dx * sz;
        float uz = dx * sy - dy * sx;
        float ul = (float) Math.sqrt(ux * ux + uy * uy + uz * uz);
        ux = ux / ul * H; uy = uy / ul * H; uz = uz / ul * H;

        // Quad in the 'side' plane (normal ~ up direction).
        quad(ax - sx, ay - sy, az - sz, bx - sx, by - sy, bz - sz,
                bx + sx, by + sy, bz + sz, ax + sx, ay + sy, az + sz,
                ux, uy, uz, m);
        // Quad in the 'up' plane (normal ~ side direction).
        quad(ax - ux, ay - uy, az - uz, bx - ux, by - uy, bz - uz,
                bx + ux, by + uy, bz + uz, ax + ux, ay + uy, az + uz,
                sx, sy, sz, m);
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
        if (frustumMesh      != null) frustumMesh.dispose();
        if (frustumFacesMesh != null) frustumFacesMesh.dispose();
        if (lodBorderMesh    != null) lodBorderMesh.dispose();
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
