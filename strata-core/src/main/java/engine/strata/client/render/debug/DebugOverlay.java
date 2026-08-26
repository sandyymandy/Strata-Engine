package engine.strata.client.render.debug;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.strata.client.StrataClient;
import engine.strata.client.render.Camera;
import engine.strata.client.render.MasterRenderer;
import engine.strata.client.network.AbstractClientPlayerEntity;
import engine.strata.client.input.Keybinds;
import engine.strata.client.ui.Panel;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.ClientWorld;
import engine.strata.client.render.mesh.ChunkMeshBuilder;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.function.IntSupplier;

// ===============================================================
// DebugOverlay
// ===============================================================

/**
 * The F3 screen: the readouts, the wireframe toggles, and the chord handling that
 * drives them.
 *
 * <p>Kept out of {@link StrataClient} because it is a self-contained feature with a
 * dozen small pieces, and a client that owns the window, the world mirror, the
 * connection and the loop does not also need to own the text on top of them.
 */
public final class DebugOverlay {

    private static final Logger LOG = CoreLogger.get(DebugOverlay.class);

    private final HeliosRenderEngine engine;
    private final Camera camera;
    private final MasterRenderer renderer;
    private final DebugRenderer debugRenderer;
    private final ClientWorld world;
    private final ChunkMeshBuilder mesher;
    private final IntSupplier chunksReceived;

    private final DebugHud hud = new DebugHud();
    private final DebugHudPanel panel;

    private AbstractClientPlayerEntity focus;
    private float fpsSmoothed;
    private Panel gamePanel;

    // ===============================================================
    // Construction
    // ===============================================================

    public DebugOverlay(HeliosRenderEngine engine, Camera camera, MasterRenderer renderer,
                 DebugRenderer debugRenderer, ClientWorld world, ChunkMeshBuilder mesher,
                 IntSupplier chunksReceived) {
        this.engine = engine;
        this.camera = camera;
        this.renderer = renderer;
        this.debugRenderer = debugRenderer;
        this.world = world;
        this.mesher = mesher;
        this.chunksReceived = chunksReceived;
        this.panel = new DebugHudPanel(hud, debugRenderer);

        debugRenderer.setChunkManager(world.getChunkManager());
        if (world.getPhysicsManager() != null) {
            debugRenderer.setPhysicsManager(world.getPhysicsManager());
        }
        buildModules();
    }

    private void buildModules() {
        hud.register(new DebugModule("fps", "Performance",
                () -> List.of(
                        String.format("FPS: %.0f", fpsSmoothed),
                        String.format("Frame: %.2f ms", fpsSmoothed > 0f ? 1000f / fpsSmoothed : 0f)
                ), true));

        hud.register(new DebugModule("world", "World / Position",
                () -> {
                    if (focus == null) return List.of("No player");
                    Vec3d p = focus.getPosition();
                    int cx = (int) Math.floor(p.getX()) >> 5;
                    int cy = (int) Math.floor(p.getY()) >> 5;
                    int cz = (int) Math.floor(p.getZ()) >> 5;
                    return List.of(
                            String.format("XYZ: %.2f  %.2f  %.2f", p.getX(), p.getY(), p.getZ()),
                            String.format("Chunk: %d, %d, %d   Yaw: %.1f  Pitch: %.1f",
                                    cx, cy, cz, camera.getYaw(), camera.getPitch()),
                            "Render dist: " + world.getChunkManager().horizontalRenderDistance()
                                    + "h / " + world.getChunkManager().verticalRenderDistance() + "v chunks"
                    );
                }, false));

        hud.register(new DebugModule("render", "Render Stats",
                () -> {
                    var cr = renderer.chunkRenderer();
                    return List.of(
                            "Submitted (frustum): " + cr.chunksRendered() + "  culled: " + cr.chunksCulled(),
                            "Uploaded meshes: " + cr.uploadedMeshCount(),
                            "GPU occlusion: " + engine.occlusionDrawStats(),
                            "LOD sections: " + renderer.lodManager().residentSections()
                                    + "  suppressed: " + cr.lodCulledOverChunks(),
                            "Chunks held for promotion: " + cr.chunksHeldForPromotion(),
                            "Upload cost: " + renderer.streamingCostStats(),
                            "Arena uploads: " + engine.chunkUploadStats()
                    );
                }, false));

        hud.register(new DebugModule("cull", "Culling / Debug",
                () -> List.of(
                        "Frustum+Occlusion: " + (camera.isCullFrozen() ? "FROZEN (F3+F11)" : "live"),
                        "Wireframe: " + (engine.isWireframe() ? "ON" : "off") + "  (F3+F12)",
                        "Framerate: " + StrataClient.getInstance()
                                .getFramerateCap().getDisplayName() + "  (F1 cycles)"
                ), false));

        hud.register(new DebugModule("chunk", "Chunk / Mesh",
                () -> {
                    var cm = world.getChunkManager();
                    return List.of(
                            "Chunks: " + cm.getTotalChunks() + "  Regions: " + cm.getTotalRegions()
                                    + "  received: " + chunksReceived.getAsInt(),
                            "MeshQ: " + mesher.queueSize() + "  UploadQ: " + mesher.uploadQueueSize(),
                            String.format("Mem: %.2f MB", cm.getTotalMemoryUsageMB())
                    );
                }, false));
    }

    // ===============================================================
    // Frame
    // ===============================================================

    /**
     * Handles the debug keybinds and updates the smoothed framerate readout.
     *
     * @param deltaSeconds wall-clock seconds since the previous frame.
     */
    public void beginFrame(float deltaSeconds) {
        if (deltaSeconds > 0f) {
            float instant = 1.0f / deltaSeconds;
            fpsSmoothed = (fpsSmoothed <= 0f) ? instant : fpsSmoothed * 0.9f + instant * 0.1f;
        }
        handleKeybinds();
    }

    public void focusOn(AbstractClientPlayerEntity player) {
        this.focus = player;
    }

    /** @return the panel to show: the debug HUD when visible, otherwise the game's. */
    public Panel activePanel() {
        return hud.isVisible() ? panel : gamePanel;
    }

    public void setGamePanel(Panel panel) {
        this.gamePanel = panel;
    }

    public Panel gamePanel() {
        return gamePanel;
    }

    // ===============================================================
    // Keybinds — F3 as modifier
    // ===============================================================

    private boolean chordFired = false;

    private void handleKeybinds() {
        if (Keybinds.DEBUG_HUD.isPressedFrame()) {
            if (Keybinds.DEBUG_WORLD.isJustPressedFrame()) toggle("world");
            if (Keybinds.DEBUG_RENDER.isJustPressedFrame()) toggle("render");
            if (Keybinds.DEBUG_CHUNK.isJustPressedFrame()) toggle("chunk");
            if (Keybinds.DEBUG_PHYSICS.isJustPressedFrame()) toggle("physics");
            if (Keybinds.DEBUG_CHUNK_BORDERS.isJustPressedFrame()) {
                debugRenderer.toggle(DebugRenderer.CHUNK_BORDERS);
                chordFired = true;
            }
            if (Keybinds.DEBUG_REGION_BORDERS.isJustPressedFrame()) {
                debugRenderer.toggle(DebugRenderer.REGION_BORDERS);
                chordFired = true;
            }
            if (Keybinds.DEBUG_COLLISION.isJustPressedFrame()) {
                debugRenderer.toggle(DebugRenderer.COLLISION_BOXES);
                chordFired = true;
            }
            if (Keybinds.DEBUG_LOD_BORDERS.isJustPressedFrame()) {
                debugRenderer.toggle(DebugRenderer.LOD_BORDERS);
                chordFired = true;
            }
            if (Keybinds.DEBUG_FREEZE_CULL.isJustPressedFrame()) {
                toggleCullFreeze();
                chordFired = true;
            }
            if (Keybinds.DEBUG_WIREFRAME.isJustPressedFrame()) {
                engine.setWireframe(!engine.isWireframe());
                chordFired = true;
            }
        } else if (Keybinds.DEBUG_HUD.isJustReleasedFrame()) {
            /*
             * Only a tap toggles the HUD, never a chord. chordFired accumulates over
             * the whole hold, so releasing F3 after F3+F4 leaves the HUD alone.
             */
            if (!chordFired) {
                hud.toggleVisible();
            }
            chordFired = false;
        }
    }

    private void toggle(String module) {
        hud.toggleModule(module);
        chordFired = true;
    }

    /**
     * Freezes or unfreezes frustum and occlusion culling, snapshotting the frozen
     * frustum for the wireframe overlay and holding the resident chunk set still so
     * the snapshot is not disturbed while the camera moves around it.
     */
    private void toggleCullFreeze() {
        boolean frozen = camera.toggleCullFreeze();
        debugRenderer.setShowFrustum(frozen);
        world.setStreamingPaused(frozen);
        if (frozen) {
            float[] corners = new float[24];
            camera.frozenFrustumCorners(corners);
            debugRenderer.setFrustumCorners(corners);
        }
        LOG.info("Cull freeze {}", frozen ? "ENABLED" : "DISABLED");
    }
}
