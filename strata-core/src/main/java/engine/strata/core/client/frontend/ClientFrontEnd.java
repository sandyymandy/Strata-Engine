package engine.strata.core.client.frontend;

import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.strata.core.client.frontend.render.Camera;
import engine.strata.core.client.frontend.render.MasterRenderer;
import engine.strata.core.client.frontend.render.RenderPipeline;
import engine.strata.core.debug.DebugHud;
import engine.strata.core.debug.DebugHudPanel;
import engine.strata.core.debug.DebugModule;
import engine.strata.core.debug.DebugRenderer;
import engine.strata.core.entity.entities.PlayerEntity;
import engine.strata.core.input.InputSystem;
import engine.strata.core.input.Keybinds;
import engine.strata.core.ui.Panel;
import engine.strata.core.ui.UiManager;
import engine.strata.core.util.CoreLogger;
import engine.strata.core.util.Vec3d;
import engine.strata.core.world.World;
import org.apache.logging.log4j.Logger;

import java.util.List;

// ===============================================================
// ClientFrontEnd
// ===============================================================

/**
 * The client's rendering and view half: camera, master renderer, UI manager,
 * and modular debug HUD + wireframe overlays. All 2-D UI is drawn by a
 * {@link Panel} through the engine's dedicated orthographic UI pass; set the
 * active panel with {@link #setPanel(Panel)}.
 */
public final class ClientFrontEnd {

    private static final Logger LOG = CoreLogger.get(ClientFrontEnd.class);

    private final HeliosRenderEngine engine;
    private final InputSystem        input;
    private final Camera             camera;
    private final MasterRenderer     masterRenderer;
    private final World              world;
    private final DebugRenderer      debugRenderer;
    private final UiManager          uiManager;
    private final DebugHudPanel      debugPanel;

    private PlayerEntity focusedPlayer;
    private float fpsSmoothed = 0f;
    private final DebugHud debugHud = new DebugHud();

    private Panel gamePanel;

    // ===============================================================
    // Construction
    // ===============================================================

    public ClientFrontEnd(HeliosRenderEngine engine, InputSystem input, World world,
                          DebugRenderer debugRenderer, UiManager uiManager) {
        this.engine        = engine;
        this.input         = input;
        this.world         = world;
        this.debugRenderer = debugRenderer;
        this.camera        = new Camera();
        this.masterRenderer = new MasterRenderer(engine, camera, world);
        this.masterRenderer.setDebugRenderer(debugRenderer);
        this.uiManager     = uiManager;

        debugRenderer.setChunkManager(world.getChunkManager());

        masterRenderer.pipeline().register(
                RenderPipeline.StagePhase.DEBUG, "DebugWireframes",
                (draws, pt, dt) -> debugRenderer.submit(draws));

        buildDebugModules();
        this.debugPanel = new DebugHudPanel(debugHud, debugRenderer);

        LOG.info("[ClientFrontEnd] - Init - Frontend initialized");
    }

    // ===============================================================
    // Panel API
    // ===============================================================

    /**
     * Sets the active game UI panel. When the debug HUD is visible it takes
     * precedence; otherwise this panel is shown.
     *
     * @param panel the panel to display, or {@code null} for none.
     */
    public void setPanel(Panel panel) {
        this.gamePanel = panel;
        applyActivePanel();
    }

    public Panel getPanel() {
        return gamePanel;
    }

    private void applyActivePanel() {
        uiManager.setPanel(debugHud.isVisible() ? debugPanel : gamePanel);
    }

    // ===============================================================
    // Debug HUD modules
    // ===============================================================

    private void buildDebugModules() {
        debugHud.register(new DebugModule("fps", "Performance",
                () -> List.of(
                        String.format("FPS: %.0f", fpsSmoothed),
                        String.format("Frame: %.2f ms", fpsSmoothed > 0f ? 1000f / fpsSmoothed : 0f)
                ), true));

        debugHud.register(new DebugModule("world", "World / Position",
                () -> {
                    if (focusedPlayer == null) return List.of("No player");
                    Vec3d p = focusedPlayer.getPosition();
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

        debugHud.register(new DebugModule("render", "Render Stats",
                () -> {
                    var cr = masterRenderer.chunkRenderer();
                    return List.of(
                        "Chunks rendered: " + cr.chunksRendered() + "  culled: " + cr.chunksCulled(),
                        "Uploaded meshes: " + cr.uploadedMeshCount()
                    );
                }, false));

        debugHud.register(new DebugModule("chunk", "Chunk / Mesh",
                () -> {
                    var cm = world.getChunkManager();
                    var mb = world.getChunkMeshBuilder();
                    return List.of(
                        "Chunks: " + cm.getTotalChunks() + "  Regions: " + cm.getTotalRegions(),
                        "MeshQ: " + mb.queueSize() + "  UploadQ: " + mb.uploadQueueSize(),
                        String.format("Mem: %.2f MB", cm.getTotalMemoryUsageMB())
                    );
                }, false));

//        debugHud.register(new DebugModule("physics", "Physics",
//                () -> {
//                    var pm = world.getPhysicsManager();
//                    if (pm == null) return List.of("Physics: disabled");
//                    return List.of(
//                        "Bodies: " + pm.getActivePhysicsCount(),
//                        pm.getDebugInfo()
//                    );
//                }, false));

        var pm = world.getPhysicsManager();
        if (pm != null) debugRenderer.setPhysicsManager(pm);
    }

    // ===============================================================
    // Focus
    // ===============================================================

    public void focusOn(PlayerEntity player) { this.focusedPlayer = player; }

    // ===============================================================
    // Frame
    // ===============================================================

    public void beginFrame(float partialTicks) {
        input.update();
        handleDebugKeybinds();
        if (focusedPlayer != null) {
            camera.update(focusedPlayer, engine.renderSurface(), partialTicks, false);
        }

        RenderSurface surface = engine.renderSurface();
        uiManager.render(
                surface.framebufferWidth(), surface.framebufferHeight(),
                (float) surface.getMouseX(), (float) surface.getMouseY(), false);

        masterRenderer.beginFrame();
    }

    public void render(float partialTicks, float deltaSeconds) {
        // Exponential moving average of instantaneous FPS for a stable readout.
        if (deltaSeconds > 0f) {
            float instant = 1.0f / deltaSeconds;
            fpsSmoothed = (fpsSmoothed <= 0f) ? instant : fpsSmoothed * 0.9f + instant * 0.1f;
        }
        masterRenderer.render(partialTicks, deltaSeconds);
    }

    // ===============================================================
    // Debug keybinds — F3 as modifier
    // ===============================================================

    private boolean f3ChordFired = false;

    private void handleDebugKeybinds() {
        boolean f3Held = Keybinds.DEBUG_HUD.isPressedFrame();
        if (f3Held) {
            if (Keybinds.DEBUG_WORLD.isJustPressedFrame())          { debugHud.toggleModule("world");    f3ChordFired = true; }
            if (Keybinds.DEBUG_RENDER.isJustPressedFrame())         { debugHud.toggleModule("render");   f3ChordFired = true; }
            if (Keybinds.DEBUG_CHUNK.isJustPressedFrame())          { debugHud.toggleModule("chunk");    f3ChordFired = true; }
            if (Keybinds.DEBUG_PHYSICS.isJustPressedFrame())        { debugHud.toggleModule("physics");  f3ChordFired = true; }
            if (Keybinds.DEBUG_CHUNK_BORDERS.isJustPressedFrame())  { debugRenderer.toggle(DebugRenderer.CHUNK_BORDERS);   f3ChordFired = true; }
            if (Keybinds.DEBUG_REGION_BORDERS.isJustPressedFrame()) { debugRenderer.toggle(DebugRenderer.REGION_BORDERS);  f3ChordFired = true; }
            if (Keybinds.DEBUG_COLLISION.isJustPressedFrame())      { debugRenderer.toggle(DebugRenderer.COLLISION_BOXES); f3ChordFired = true; }
        } else if (Keybinds.DEBUG_HUD.isJustReleasedFrame()) {
            // Only toggle visibility if F3 was tapped alone — never as part of a
            // chord. f3ChordFired accumulates across the whole hold, so releasing
            // F3 after F3+F4 (etc.) will not flip the HUD off.
            if (!f3ChordFired) {
                debugHud.toggleVisible();
                applyActivePanel();
            }
            f3ChordFired = false;
        }
    }

    // ===============================================================
    // Accessors & Teardown
    // ===============================================================

    public Camera getCamera()                 { return camera; }
    public MasterRenderer getMasterRenderer() { return masterRenderer; }
    public DebugHud getDebugHud()             { return debugHud; }
    public DebugRenderer getDebugRenderer()   { return debugRenderer; }
    public UiManager getUiManager()           { return uiManager; }

    public void shutDown() {
        debugRenderer.dispose();
        uiManager.dispose();
        masterRenderer.cleanup();
        LOG.info("[ClientFrontEnd] - Shutdown");
    }
}
