package engine.strata.client.ui.layout;

// ===============================================================
// Rect
// ===============================================================

/**
 * A box in logical UI units, with the origin at the top left.
 *
 * <p>Logical rather than physical: the builder applies the GUI scale on the way to the
 * screen, so nothing that computes a layout has to know what the framebuffer is.
 */
public record Rect(float x, float y, float width, float height) {

    public static final Rect EMPTY = new Rect(0, 0, 0, 0);

    public float right() {
        return x + width;
    }

    public float bottom() {
        return y + height;
    }

    public boolean contains(float pointX, float pointY) {
        return pointX >= x && pointX <= right() && pointY >= y && pointY <= bottom();
    }

    /** Shrinks by an inset on every side, never past nothing. */
    public Rect shrink(Insets by) {
        return new Rect(x + by.left(), y + by.top(),
                Math.max(0, width - by.left() - by.right()),
                Math.max(0, height - by.top() - by.bottom()));
    }

    public Rect withSize(float newWidth, float newHeight) {
        return new Rect(x, y, newWidth, newHeight);
    }
}
