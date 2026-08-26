package engine.strata.client.ui.widget;

import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.layout.Insets;
import engine.strata.client.ui.layout.Rect;
// ===============================================================
// Button
// ===============================================================

/**
 * A box that does something when it is pressed.
 *
 * <p>The second widget, and the reason the base class is shaped the way it is: one built
 * around {@link TextField} alone would have been a text field with a superclass.
 */
public final class Button extends Widget {

    private static final Insets PADDING = Insets.of(4, 10);
    private static final float SCALE = 1.0f;

    private String text;
    private final Runnable onPress;

    private boolean hovered;
    private boolean held;

    public Button(String text, Runnable onPress) {
        this.text = text == null ? "" : text;
        this.onPress = onPress;
    }

    public Button text(String text) {
        this.text = text == null ? "" : text;
        return this;
    }

    @Override
    public float preferredWidth(UiBuilder ui) {
        return ui.textWidth(text, SCALE) + PADDING.horizontal();
    }

    @Override
    public float preferredHeight(UiBuilder ui) {
        return ui.lineHeight(SCALE) + PADDING.vertical();
    }

    @Override
    public boolean focusable() {
        return true;
    }

    /**
     * Pressed on release inside the box rather than on the press, so a click begun by
     * mistake can be taken back by moving off it &mdash; which is what every button
     * everywhere does and what makes one safe to put beside a destructive one.
     */
    @Override
    public boolean handle(UiInput in, UiBuilder ui) {
        hovered = bounds().contains(in.mouseX(), in.mouseY());

        if (in.mousePressed() && hovered) {
            held = true;
            return true;
        }
        if (held && !in.mouseDown()) {
            held = false;
            if (hovered) {
                press();
                return true;
            }
        }
        return false;
    }

    /** Runs it, which focus and the keyboard also do. */
    public void press() {
        if (enabled() && onPress != null) {
            onPress.run();
        }
    }

    @Override
    public void render(UiBuilder ui) {
        Rect box = bounds();
        float shade = !enabled() ? 0.18f : held && hovered ? 0.42f : hovered ? 0.34f : 0.26f;
        ui.rect(box.x(), box.y(), box.width(), box.height(), shade, shade, shade, 0.9f);

        float alpha = enabled() ? 1.0f : 0.5f;
        float textX = box.x() + (box.width() - ui.textWidth(text, SCALE)) * 0.5f;
        float textY = box.y() + (box.height() - ui.lineHeight(SCALE)) * 0.5f;
        ui.text(text, textX, textY, SCALE, 1.0f, 1.0f, 1.0f, alpha);
    }

    /** Shown around whichever widget the screen says has focus. */
    @Override
    public void onFocusChanged(boolean focused) {
        this.hovered = focused || hovered;
    }
}
