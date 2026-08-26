package engine.strata.client.ui;

import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.frame.UiDrawData;
import engine.strata.api.registry.Identifier;
import engine.strata.common.util.CoreLogger;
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
        LOG.info("UI system ready (white slot {})", whiteTexIndex);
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
            LOG.info("Active panel: {}",
                    panel.getClass().getSimpleName());
        } else {
            LOG.info("Cleared");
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
     * @param in what happened this frame.
     */
    public void render(UiInput in) {
        drawData.clear();

        if (activePanel != null && in.screenWidth() > 0 && in.screenHeight() > 0) {
            UiBuilder builder = new UiBuilder(drawData, font, whiteTexIndex,
                    in.screenWidth(), in.screenHeight(), in.scale());
            /*
             * The builder is made first and handed to input as well, because a widget
             * turning a click into a caret index has to measure the text it is about to
             * draw, and only the builder knows the font.
             */
            activePanel.input(in, builder);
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
