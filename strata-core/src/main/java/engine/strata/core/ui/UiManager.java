package engine.strata.core.ui;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.frame.UiDrawData;
import engine.strata.api.registry.Identifier;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// UiManager
// ===============================================================

/**
 * Owns the active {@link Panel} and turns it into UI geometry each frame.
 *
 * <p>The manager resolves the bindless slot of the 1×1 white texture (used for
 * solid fills and glyph tinting), builds a {@link UiDrawData} by letting the
 * current panel draw into a {@link UiBuilder}, and submits it to the render
 * engine's dedicated orthographic UI pass via
 * {@link HeliosRenderEngine#submitUi}.
 *
 * <p>This system is fully decoupled from the 3-D pipeline: it never uploads a
 * mesh, never touches the camera, and cannot produce the degenerate geometry
 * that crashed earlier text approaches. Panels are swapped with
 * {@link #setPanel(Panel)}.
 */
public final class UiManager {

    private static final Logger LOG = CoreLogger.get(UiManager.class);

    private final HeliosRenderEngine engine;
    private final UiFont font = new UiFont();
    private final UiDrawData drawData = new UiDrawData();

    private int whiteTexIndex = 0;
    private Panel activePanel;

    public UiManager(HeliosRenderEngine engine) {
        this.engine = engine;
    }

    // ===============================================================
    // Initialisation
    // ===============================================================

    /**
     * Resolves the white texture slot. Call once after the bindless texture
     * table is ready (e.g. right after material bake).
     */
    public void init() {
        whiteTexIndex = engine.resolveTexture(
                Identifier.of(Identifier.ENGINE_NAMESPACE, "textures/debug/debug_white"));
        LOG.info("[UiManager] - Init - UI system ready (white slot {})", whiteTexIndex);
    }

    // ===============================================================
    // Panel management
    // ===============================================================

    /**
     * Sets the active panel, replacing any current one. Passing {@code null}
     * clears the UI.
     *
     * @param panel the new panel, or {@code null}.
     */
    public void setPanel(Panel panel) {
        if (activePanel == panel) return;
        if (activePanel != null) activePanel.onDetach();
        activePanel = panel;
        if (activePanel != null) {
            activePanel.onAttach();
            LOG.info("[UiManager] - Panel - Active panel: {}",
                    panel.getClass().getSimpleName());
        } else {
            LOG.info("[UiManager] - Panel - Cleared");
        }
    }

    /** @return the active panel, or {@code null}. */
    public Panel getPanel() {
        return activePanel;
    }

    // ===============================================================
    // Per-frame
    // ===============================================================

    /**
     * Runs the active panel's input and render for this frame, then submits the
     * resulting geometry to the engine's UI pass. Safe to call every frame; when
     * no panel is set, it submits empty data (drawing nothing).
     *
     * @param screenW   framebuffer width in pixels.
     * @param screenH   framebuffer height in pixels.
     * @param mouseX    cursor X in pixels.
     * @param mouseY    cursor Y in pixels.
     * @param mouseDown whether the primary mouse button is held.
     */
    public void render(int screenW, int screenH,
                       float mouseX, float mouseY, boolean mouseDown) {
        drawData.clear();

        if (activePanel != null && screenW > 0 && screenH > 0) {
            activePanel.input(mouseX, mouseY, mouseDown, screenW, screenH);
            UiBuilder builder = new UiBuilder(drawData, font, whiteTexIndex, screenW, screenH);
            activePanel.render(builder);
            builder.finish();
        }

        engine.submitUi(drawData);
    }

    // ===============================================================
    // Teardown
    // ===============================================================

    public void dispose() {
        font.dispose();
    }
}
