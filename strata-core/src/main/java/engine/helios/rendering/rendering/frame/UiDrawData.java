package engine.helios.rendering.rendering.frame;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// UiDrawData
// ===============================================================

/**
 * Engine-agnostic container for one frame of UI geometry, handed from the
 * game/UI layer to the render backend. It holds an interleaved vertex array
 * ({@code pos.x, pos.y, u, v, r, g, b, a} per vertex, in screen-pixel space)
 * plus a list of {@link Batch batches} that each bind one bindless texture
 * index and cover a contiguous span of vertices.
 *
 * <p>The UI is drawn as a triangle list, so batches reference vertex ranges
 * whose length is a multiple of three. There is no index buffer; quads are
 * pre-expanded to six vertices by the builder.
 *
 * <p>The backend uploads {@link #vertices()} into a persistently-mapped host
 * buffer each frame — no staging transfer, no device-local copy — which is
 * both fast and free of the queue-submission hazards that a per-frame mesh
 * upload would introduce.
 */
public final class UiDrawData {

    /** Floats per UI vertex: pos(2) + uv(2) + colour(4). */
    public static final int FLOATS_PER_VERTEX = 8;

    private float[] vertices = new float[4096];
    private int floatCount = 0;

    private final List<Batch> batches = new ArrayList<>();

    // ===============================================================
    // Building
    // ===============================================================

    /** Clears all geometry for reuse next frame. Retains backing capacity. */
    public void clear() {
        floatCount = 0;
        batches.clear();
    }

    /**
     * Appends one vertex in screen-pixel space.
     *
     * @param x pixel X (origin top-left).
     * @param y pixel Y (origin top-left, y grows down).
     * @param u texture U.
     * @param v texture V.
     * @param r red   [0,1].
     * @param g green [0,1].
     * @param b blue  [0,1].
     * @param a alpha [0,1].
     */
    public void vertex(float x, float y, float u, float v,
                       float r, float g, float b, float a) {
        ensure(FLOATS_PER_VERTEX);
        vertices[floatCount++] = x;
        vertices[floatCount++] = y;
        vertices[floatCount++] = u;
        vertices[floatCount++] = v;
        vertices[floatCount++] = r;
        vertices[floatCount++] = g;
        vertices[floatCount++] = b;
        vertices[floatCount++] = a;
    }

    /**
     * Records a batch covering the vertices appended since the previous batch.
     *
     * @param textureIndex the bindless texture slot to sample.
     * @param firstVertex  first vertex index in this batch.
     * @param vertexCount  number of vertices (a multiple of three).
     */
    public void batch(int textureIndex, int firstVertex, int vertexCount) {
        if (vertexCount <= 0) return;
        batches.add(new Batch(textureIndex, firstVertex, vertexCount));
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the number of vertices accumulated. */
    public int vertexCount() {
        return floatCount / FLOATS_PER_VERTEX;
    }

    /** @return the raw interleaved vertex float array (valid up to {@link #floatCount()}). */
    public float[] vertices() {
        return vertices;
    }

    /** @return the number of valid floats in {@link #vertices()}. */
    public int floatCount() {
        return floatCount;
    }

    /** @return the batch list, in submission order. */
    public List<Batch> batches() {
        return batches;
    }

    /** @return {@code true} if there is nothing to draw. */
    public boolean isEmpty() {
        return batches.isEmpty() || floatCount == 0;
    }

    // ===============================================================
    // Internals
    // ===============================================================

    private void ensure(int extra) {
        int need = floatCount + extra;
        if (need > vertices.length) {
            int cap = vertices.length;
            while (cap < need) cap <<= 1;
            float[] bigger = new float[cap];
            System.arraycopy(vertices, 0, bigger, 0, floatCount);
            vertices = bigger;
        }
    }

    /**
     * A contiguous run of UI vertices sharing one bindless texture index.
     *
     * @param textureIndex bindless slot to sample.
     * @param firstVertex  inclusive start vertex.
     * @param vertexCount  vertex count (multiple of three).
     */
    public record Batch(int textureIndex, int firstVertex, int vertexCount) {}
}
