package engine.helios.rendering.rendering.mesh;

// ===============================================================
// VertexLayout
// ===============================================================

/**
 * Describes the interleaved per-vertex attribute layout used by Helios meshes.
 *
 * <p>The deferred PBR geometry pass needs enough per-vertex data to populate
 * the G-buffer with correct world-space normals and tangent-space normal
 * mapping. The canonical Helios layout is therefore:
 *
 * <pre>
 *   location 0 : vec3  position   (12 bytes)
 *   location 1 : vec3  normal     (12 bytes)
 *   location 2 : vec4  tangent    (16 bytes)  // xyz = tangent, w = handedness
 *   location 3 : vec2  uv         ( 8 bytes)
 *   location 4 : vec4  color      (16 bytes)  // vertex tint, defaults to white
 * </pre>
 *
 * <p>Total stride is {@value #STRIDE_BYTES} bytes. This layout is fixed rather
 * than dynamically composed: a stable stride lets the geometry pipeline and
 * every addon shader agree on attribute locations without renegotiation, which
 * is what keeps the hot path allocation-free.
 */
public final class VertexLayout {

    private VertexLayout() {
    }

    /** Attribute location for {@code vec3} position. */
    public static final int LOC_POSITION = 0;

    /** Attribute location for {@code vec3} normal. */
    public static final int LOC_NORMAL = 1;

    /** Attribute location for {@code vec4} tangent (w = handedness sign). */
    public static final int LOC_TANGENT = 2;

    /** Attribute location for {@code vec2} texture coordinate. */
    public static final int LOC_UV = 3;

    /** Attribute location for {@code vec4} vertex color/tint. */
    public static final int LOC_COLOR = 4;

    /** Number of {@code float} components per vertex (3+3+4+2+4). */
    public static final int FLOATS_PER_VERTEX = 16;

    /** Byte stride between consecutive vertices. */
    public static final int STRIDE_BYTES = FLOATS_PER_VERTEX * Float.BYTES;

    // ===============================================================
    // Attribute Byte Offsets
    // ===============================================================

    /** Byte offset of the position attribute within a vertex. */
    public static final int OFFSET_POSITION = 0;

    /** Byte offset of the normal attribute within a vertex. */
    public static final int OFFSET_NORMAL = 3 * Float.BYTES;

    /** Byte offset of the tangent attribute within a vertex. */
    public static final int OFFSET_TANGENT = 6 * Float.BYTES;

    /** Byte offset of the uv attribute within a vertex. */
    public static final int OFFSET_UV = 10 * Float.BYTES;

    /** Byte offset of the color attribute within a vertex. */
    public static final int OFFSET_COLOR = 12 * Float.BYTES;
}
