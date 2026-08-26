package engine.strata.client.ui;

import engine.helios.rendering.rendering.frame.UiDrawData;
import engine.strata.client.ui.layout.Rect;
import engine.strata.client.ui.widget.Screen;

// ===============================================================
// UiBuilder
// ===============================================================

/**
 * The drawing surface handed to a {@link Panel} each frame. Panels call
 * {@link #rect}, {@link #text}, and friends to describe their contents in
 * <em>logical</em> units; the builder applies the GUI scale, accumulates geometry
 * into a {@link UiDrawData} and splits it into texture-keyed batches automatically.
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

    /**
     * Physical pixels per logical unit.
     *
     * <p>Applied here because this is the one place every draw call passes through, so it
     * cannot be forgotten. A scale widgets are trusted to apply is a scale that is missing
     * from whichever widget was written last.
     */
    private final float scale;

    private int currentTex = -1;
    private int batchStart = 0;

    UiBuilder(UiDrawData data, UiFont font, int whiteTexIndex,
              int logicalWidth, int logicalHeight, float scale) {
        this.data = data;
        this.font = font;
        this.whiteTexIndex = whiteTexIndex;
        this.screenW = logicalWidth;
        this.screenH = logicalHeight;
        this.scale = scale <= 0 ? 1.0f : scale;
    }

    // ===============================================================
    // Screen metrics
    // ===============================================================

    /** @return the drawable width in logical units, which is what a layout works in. */
    public int screenWidth()  { return screenW; }

    /** @return the drawable height in logical units. */
    public int screenHeight() { return screenH; }

    /** @return the whole logical surface, for anchoring against. */
    public Rect screen() { return new Rect(0, 0, screenWidth(), screenHeight()); }

    public float scale() { return scale; }

    /** @return the font, for anything that has to reach past {@link #textWidth}. */
    public UiFont font() { return font; }

    /**
     * @return how wide this text draws, in logical units.
     *
     *         <p>Routed through here rather than asked of the font, which answers in
     *         physical pixels. A field mapping a click to a caret index by measuring is
     *         wrong by exactly the scale otherwise, and it would be the only part of the
     *         widget that was.
     */
    public float textWidth(String text, float textScale) {
        return font.measureWidth(text, textScale * scale) / scale;
    }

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
        x *= scale;
        y *= scale;
        float x2 = x + w * scale;
        float y2 = y + h * scale;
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
     * @return the width of the drawn text, in logical units.
     */
    public float text(String s, float x, float y, float r, float g, float b) {
        return text(s, x, y, 1.5f, r, g, b, 1f);
    }

    /**
     * Draws text with an explicit scale and colour.
     *
     * @return the width of the drawn text, in logical units.
     */
    public float text(String s, float x, float y, float textScale,
                      float r, float g, float b, float a) {
        useTexture(whiteTexIndex);
        font.append(data, whiteTexIndex, s, x * scale, y * scale, textScale * scale,
                r, g, b, a);
        return textWidth(s, textScale);
    }

    /** @return line height in logical units, for laying out multi-line text. */
    public float lineHeight(float textScale) {
        return UiFont.lineHeight(textScale);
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
