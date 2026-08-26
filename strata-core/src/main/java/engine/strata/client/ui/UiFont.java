package engine.strata.client.ui;

import engine.helios.rendering.rendering.frame.UiDrawData;
import org.lwjgl.stb.STBEasyFont;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

// ===============================================================
// UiFont
// ===============================================================

/**
 * Rasterises text into screen-space quads using {@link STBEasyFont} and appends
 * them to a {@link UiDrawData}. This is a pure CPU helper — it produces
 * pixel-space geometry that the orthographic UI pass turns into clip space, so
 * there is no camera, no perspective, and no possibility of the degenerate
 * geometry that crashed earlier text approaches.
 *
 * <p>STB Easy Font emits four vertices per glyph quad; each quad is expanded
 * here into two triangles (six vertices) so it draws directly under the UI
 * pass's triangle-list topology. Text quads sample the white texture slot, so
 * the glyph colour comes entirely from the per-vertex tint.
 */
public final class UiFont {

    /** STB Easy Font: 4 floats per vertex (x, y, z, colour), 4 verts per quad. */
    private static final int STB_BYTES_PER_VERT = 4 * Float.BYTES;
    private static final int STB_VERTS_PER_QUAD = 4;

    /** Native scratch buffer for STB output; grown on demand. */
    private ByteBuffer scratch = MemoryUtil.memAlloc(64 * 1024);

    /** Approximate line height of the STB font at scale 1. */
    public static final float BASE_LINE_HEIGHT = 12f;

    /**
     * Appends {@code text} to {@code out} at pixel position {@code (x, y)},
     * scaled by {@code scale}, tinted {@code (r, g, b, a)}, sampling
     * {@code whiteTexIndex}. Returns the number of vertices appended, so the
     * caller can accumulate them into a batch.
     *
     * @param out           destination geometry.
     * @param whiteTexIndex bindless slot of the 1×1 white texture.
     * @param text          string to draw.
     * @param x             left pixel position.
     * @param y             top pixel position.
     * @param scale         pixel scale multiplier.
     * @param r,g,b,a       glyph tint.
     * @return the number of vertices appended.
     */
    public int append(UiDrawData out, int whiteTexIndex, String text,
                      float x, float y, float scale,
                      float r, float g, float b, float a) {
        if (text == null || text.isEmpty()) return 0;

        ensureCapacity(text.length());
        scratch.clear();
        int quads = STBEasyFont.stb_easy_font_print(0, 0, text, null, scratch);
        if (quads <= 0) return 0;

        scratch.rewind();
        scratch.limit(quads * STB_VERTS_PER_QUAD * STB_BYTES_PER_VERT);

        int appended = 0;
        float[] qx = new float[4];
        float[] qy = new float[4];

        for (int q = 0; q < quads; q++) {
            for (int v = 0; v < 4; v++) {
                float gx = scratch.getFloat();
                float gy = scratch.getFloat();
                scratch.getFloat(); // z
                scratch.getFloat(); // colour (unused)
                qx[v] = x + gx * scale;
                qy[v] = y + gy * scale;
            }
            // STB quad winding is 0,1,2,3 clockwise; two triangles (0,1,2)(0,2,3).
            out.vertex(qx[0], qy[0], 0, 0, r, g, b, a);
            out.vertex(qx[1], qy[1], 0, 0, r, g, b, a);
            out.vertex(qx[2], qy[2], 0, 0, r, g, b, a);
            out.vertex(qx[0], qy[0], 0, 0, r, g, b, a);
            out.vertex(qx[2], qy[2], 0, 0, r, g, b, a);
            out.vertex(qx[3], qy[3], 0, 0, r, g, b, a);
            appended += 6;
        }
        return appended;
    }

    /** @return approximate pixel width of {@code text} at {@code scale}. */
    public float measureWidth(String text, float scale) {
        if (text == null || text.isEmpty()) return 0;
        return STBEasyFont.stb_easy_font_width(text) * scale;
    }

    /** @return line height in pixels at {@code scale}. */
    public static float lineHeight(float scale) {
        return BASE_LINE_HEIGHT * scale;
    }

    private void ensureCapacity(int chars) {
        // STB worst-case ~270 bytes/char.
        int needed = Math.max(64 * 1024, chars * 270);
        if (scratch.capacity() < needed) {
            MemoryUtil.memFree(scratch);
            scratch = MemoryUtil.memAlloc(needed);
        }
    }

    /** Frees the native scratch buffer. */
    public void dispose() {
        if (scratch != null) {
            MemoryUtil.memFree(scratch);
            scratch = null;
        }
    }
}
