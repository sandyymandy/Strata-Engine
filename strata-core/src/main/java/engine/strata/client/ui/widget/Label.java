package engine.strata.client.ui.widget;

import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.layout.Rect;
// ===============================================================
// Label
// ===============================================================

/** Text, sized to what it says. */
public final class Label extends Widget {

    private String text;
    private float scale = 1.0f;
    private float r = 1.0f;
    private float g = 1.0f;
    private float b = 1.0f;

    public Label(String text) {
        this.text = text == null ? "" : text;
    }

    public Label text(String text) {
        this.text = text == null ? "" : text;
        return this;
    }

    public String text() {
        return text;
    }

    public Label scale(float scale) {
        this.scale = scale;
        return this;
    }

    public Label colour(float r, float g, float b) {
        this.r = r;
        this.g = g;
        this.b = b;
        return this;
    }

    @Override
    public float preferredWidth(UiBuilder ui) {
        return ui.textWidth(text, scale);
    }

    @Override
    public float preferredHeight(UiBuilder ui) {
        return ui.lineHeight(scale);
    }

    @Override
    public void render(UiBuilder ui) {
        Rect box = bounds();
        float y = box.y() + (box.height() - ui.lineHeight(scale)) * 0.5f;
        ui.text(text, box.x(), y, scale, r, g, b, enabled() ? 1.0f : 0.5f);
    }
}
