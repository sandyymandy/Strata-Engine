package engine.strata.client.ui.widget;

import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.layout.Rect;
// ===============================================================
// Widget
// ===============================================================

/**
 * Something with a box, drawn and given input by whatever holds it.
 *
 * <p>A widget is <em>given</em> its box rather than working one out from the screen. That
 * is the difference between a widget and a piece of one screen: a field that computes its
 * own corner from the framebuffer can only ever be the chat box.
 */
public abstract class Widget {

    private Rect bounds = Rect.EMPTY;

    private boolean visible = true;
    private boolean enabled = true;

    /** How much spare space along each axis this will take; zero takes none. */
    private float growX;
    private float growY;

    /** How readily it gives way when there is not enough; zero refuses to shrink. */
    private float shrinkX = 1.0f;
    private float shrinkY = 1.0f;

    // ===============================================================
    // Size
    // ===============================================================

    /** @return the width this wants before any slack is shared out. */
    public abstract float preferredWidth(UiBuilder ui);

    /** @return the height this wants before any slack is shared out. */
    public abstract float preferredHeight(UiBuilder ui);

    /** @return the width below which it should not be squeezed. */
    public float minimumWidth(UiBuilder ui) {
        return 0;
    }

    public float minimumHeight(UiBuilder ui) {
        return 0;
    }

    // ===============================================================
    // Behaviour
    // ===============================================================

    public abstract void render(UiBuilder ui);

    /**
     * @return whether this took the input, so nothing behind it also acts on it.
     */
    public boolean handle(UiInput in, UiBuilder ui) {
        return false;
    }

    /** @return whether focus can rest here, which is what Tab walks between. */
    public boolean focusable() {
        return false;
    }

    /** Told when focus arrives or leaves, so a field can show a caret and a button cannot. */
    public void onFocusChanged(boolean focused) {
    }

    // ===============================================================
    // Box and flags
    // ===============================================================

    public Rect bounds() {
        return bounds;
    }

    /** Called by whatever lays this out; a container recurses into its children here. */
    public void layout(Rect bounds) {
        this.bounds = bounds;
    }

    public boolean visible() {
        return visible;
    }

    public Widget visible(boolean visible) {
        this.visible = visible;
        return this;
    }

    public boolean enabled() {
        return enabled;
    }

    public Widget enabled(boolean enabled) {
        this.enabled = enabled;
        return this;
    }

    public float growX() {
        return growX;
    }

    public float growY() {
        return growY;
    }

    /**
     * How much of a row's spare width this takes, relative to its siblings.
     *
     * <p>Separate from shrinking because they answer different questions: a text field
     * should take the spare width on a row while a button should not, and under pressure
     * the field should be the one that gives way rather than the button becoming
     * unreadable. One number for both forces one of the two to be wrong.
     */
    public Widget grow(float x, float y) {
        this.growX = x;
        this.growY = y;
        return this;
    }

    public float shrinkX() {
        return shrinkX;
    }

    public float shrinkY() {
        return shrinkY;
    }

    public Widget shrink(float x, float y) {
        this.shrinkX = x;
        this.shrinkY = y;
        return this;
    }
}
