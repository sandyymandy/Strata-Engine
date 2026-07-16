package engine.strata.core.ui;

import engine.helios.rendering.rendering.frame.UiDrawData;

// ===============================================================
// UiBuilder
// ===============================================================

/**
 * The drawing surface handed to a {@link Panel} each frame. Panels call
 * {@link #rect}, {@link #text}, and friends to describe their contents in
 * screen-pixel space; the builder accumulates geometry into a {@link UiDrawData}
 * and splits it into texture-keyed batches automatically.
 *
 * <p>Coordinates are pixels with the origin at the top-left, y growing down —
 * the same convention the orthographic UI pass expects. There is no camera and
 * no depth, so drawing order is submission order (later calls paint on top).
 */
public final class UiBuilder {

    private final UiDrawData data;
    private final UiFont font;
    private final int whiteTexIndex;
    private final int screenW;
    private final int screenH;

    private int currentTex = -1;
    private int batchStart = 0;

    UiBuilder(UiDrawData data, UiFont font, int whiteTexIndex, int screenW, int screenH) {
        this.data = data;
        this.font = font;
        this.whiteTexIndex = whiteTexIndex;
        this.screenW = screenW;
        this.screenH = screenH;
    }

    // ===============================================================
    // Screen metrics
    // ===============================================================

    public int screenWidth()  { return screenW; }
    public int screenHeight() { return screenH; }

    /** @return the font, for measuring text extents. */
    public UiFont font() { return font; }

    // ===============================================================
    // Primitives
    // ===============================================================

    /**
     * Draws a solid-colour filled rectangle.
     *
     * @param x,y   top-left pixel position.
     * @param w,h   size in pixels.
     * @param r,g,b,a colour.
     */
    public void rect(float x, float y, float w, float h,
                     float r, float g, float b, float a) {
        useTexture(whiteTexIndex);
        float x2 = x + w;
        float y2 = y + h;
        data.vertex(x,  y,  0, 0, r, g, b, a);
        data.vertex(x2, y,  1, 0, r, g, b, a);
        data.vertex(x2, y2, 1, 1, r, g, b, a);
        data.vertex(x,  y,  0, 0, r, g, b, a);
        data.vertex(x2, y2, 1, 1, r, g, b, a);
        data.vertex(x,  y2, 0, 1, r, g, b, a);
    }

    /**
     * Draws text at the default scale (1.5) tinted {@code (r, g, b)} opaque.
     *
     * @return the pixel width of the drawn text.
     */
    public float text(String s, float x, float y, float r, float g, float b) {
        return text(s, x, y, 1.5f, r, g, b, 1f);
    }

    /**
     * Draws text with an explicit scale and colour.
     *
     * @return the pixel width of the drawn text.
     */
    public float text(String s, float x, float y, float scale,
                      float r, float g, float b, float a) {
        useTexture(whiteTexIndex);
        font.append(data, whiteTexIndex, s, x, y, scale, r, g, b, a);
        return font.measureWidth(s, scale);
    }

    /** @return line height at the given scale, for laying out multi-line text. */
    public float lineHeight(float scale) {
        return UiFont.lineHeight(scale);
    }

    // ===============================================================
    // Batch management
    // ===============================================================

    /**
     * Switches the active texture, closing the current batch if the texture
     * changes. Called automatically by the primitives; panels drawing custom
     * textured quads can call it directly before emitting vertices.
     */
    public void useTexture(int texIndex) {
        if (texIndex == currentTex) return;
        flushBatch();
        currentTex = texIndex;
        batchStart = data.vertexCount();
    }

    /** Finalises the last open batch. Called by {@link UiManager} after a panel draws. */
    void finish() {
        flushBatch();
    }

    private void flushBatch() {
        if (currentTex < 0) return;
        int count = data.vertexCount() - batchStart;
        if (count > 0) {
            data.batch(currentTex, batchStart, count);
        }
        batchStart = data.vertexCount();
    }
}
