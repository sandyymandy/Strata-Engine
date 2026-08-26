package engine.strata.client.render.debug;

import engine.strata.client.ui.Panel;
import engine.strata.client.ui.UiBuilder;

import java.util.List;

// ===============================================================
// DebugHudPanel
// ===============================================================

/**
 * A {@link Panel} that renders the modular {@link DebugHud} — the per-module
 * diagnostic lines plus the {@link DebugRenderer} overlay toggle states — as a
 * translucent text panel in the top-left corner.
 *
 * <p>This is an ordinary UI panel: it draws through the orthographic UI pass
 * like any other screen and holds no rendering state of its own. Set it with
 * {@code client.setPanel(new DebugHudPanel(hud, debugRenderer))} (or let the
 * client toggle it on F3).
 */
public final class DebugHudPanel implements Panel {

    private static final float SCALE     = 1.5f;
    private static final float MARGIN    = 8f;
    private static final float PAD       = 6f;

    private final DebugHud hud;
    private final DebugRenderer debugRenderer;

    public DebugHudPanel(DebugHud hud, DebugRenderer debugRenderer) {
        this.hud = hud;
        this.debugRenderer = debugRenderer;
    }

    @Override
    public void render(UiBuilder ui) {
        if (!hud.isVisible()) return;

        float lineH = ui.lineHeight(SCALE);

        // Gather all lines: module output followed by overlay status.
        List<String> lines = new java.util.ArrayList<>(hud.lines());
        lines.add("");
        lines.add("== Render Overlays");
        lines.add(overlayLine(DebugRenderer.CHUNK_BORDERS,   "[F3+F8]  Chunk borders"));
        lines.add(overlayLine(DebugRenderer.REGION_BORDERS,  "[F3+F9]  Region borders"));
        lines.add(overlayLine(DebugRenderer.COLLISION_BOXES, "[F3+F10] Collision AABBs"));
        lines.add(overlayLine(DebugRenderer.FRUSTUM,         "[F3+F11] Frozen frustum"));
        lines.add(overlayLine(DebugRenderer.LOD_BORDERS,     "[F3+L]   LOD borders"));

        // Measure widest line for the background panel.
        float maxW = 0;
        for (String s : lines) {
            maxW = Math.max(maxW, ui.font().measureWidth(s, SCALE));
        }
        float panelW = maxW + PAD * 2;
        float panelH = lines.size() * lineH + PAD * 2;

        // Translucent background.
        ui.rect(MARGIN, MARGIN, panelW, panelH, 0f, 0f, 0f, 0.55f);

        // Text lines.
        float x = MARGIN + PAD;
        float y = MARGIN + PAD;
        for (String s : lines) {
            if (!s.isEmpty()) {
                boolean header = s.startsWith("==");
                if (header) {
                    ui.text(s, x, y, SCALE, 0.55f, 1.0f, 0.55f, 1f);
                } else {
                    ui.text(s, x, y, SCALE, 0.92f, 0.92f, 0.92f, 1f);
                }
            }
            y += lineH;
        }
    }

    private String overlayLine(String overlayId, String label) {
        boolean on = debugRenderer != null && debugRenderer.isActive(overlayId);
        return (on ? "[ON]  " : "[OFF] ") + label;
    }
}
