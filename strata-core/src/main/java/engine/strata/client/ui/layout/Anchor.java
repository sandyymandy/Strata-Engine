package engine.strata.client.ui.layout;

// ===============================================================
// Anchor
// ===============================================================

/**
 * Which part of a container a box is measured from.
 *
 * <p>An offset from an anchor is the same statement at every resolution, which is what a
 * position written as {@code screenHeight() - margin - height} is not.
 */
public enum Anchor {

    TOP_LEFT(0.0f, 0.0f),
    TOP_CENTRE(0.5f, 0.0f),
    TOP_RIGHT(1.0f, 0.0f),
    CENTRE_LEFT(0.0f, 0.5f),
    CENTRE(0.5f, 0.5f),
    CENTRE_RIGHT(1.0f, 0.5f),
    BOTTOM_LEFT(0.0f, 1.0f),
    BOTTOM_CENTRE(0.5f, 1.0f),
    BOTTOM_RIGHT(1.0f, 1.0f);

    private final float alongX;
    private final float alongY;

    Anchor(float alongX, float alongY) {
        this.alongX = alongX;
        this.alongY = alongY;
    }

    /**
     * Places a box of this size inside a container.
     *
     * <p>The offset always moves the box <em>away</em> from the anchored edge, so a
     * margin of eight means eight from that edge whichever edge it is &mdash; rather than
     * meaning "further right" on one side and "off the screen" on the other.
     *
     * @param within   the container's box.
     * @param width    the box's width.
     * @param height   the box's height.
     * @param offsetX  distance inward from the anchored edge horizontally.
     * @param offsetY  distance inward from the anchored edge vertically.
     */
    public Rect place(Rect within, float width, float height, float offsetX, float offsetY) {
        float x = within.x() + (within.width() - width) * alongX
                + offsetX * inwardX();
        float y = within.y() + (within.height() - height) * alongY
                + offsetY * inwardY();
        return new Rect(x, y, width, height);
    }

    private float inwardX() {
        return alongX == 1.0f ? -1.0f : 1.0f;
    }

    private float inwardY() {
        return alongY == 1.0f ? -1.0f : 1.0f;
    }
}
