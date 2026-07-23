package engine.helios.rendering.rendering.mesh;

// ===============================================================
// VertexLayout
// ===============================================================

/**
 * Describes the interleaved per-vertex attribute layout used by Helios meshes.
 *
 * <p>The deferred PBR geometry pass needs enough per-vertex data to populate the
 * G-buffer with correct world-space normals plus a material index. The compact
 * Helios layout is:
 *
 * <pre>
 *   location 0 : vec3  position   (12 bytes)
 *   location 1 : vec3  normal     (12 bytes)
 *   location 2 : vec2  uv         ( 8 bytes)
 *   location 3 : float material   ( 4 bytes)  // material index, integer-in-float
 * </pre>
 *
 * <p>Total stride is {@value #STRIDE_BYTES} bytes. This is the Phase 2b compaction
 * of the original 64-byte layout: the per-vertex tangent (16 bytes) is no longer
 * stored &mdash; the geometry vertex shader reconstructs a stable tangent from the
 * normal, which is exactly as correct as the old constant placeholder tangent for
 * axis-aligned voxel faces &mdash; and the 16-byte vertex colour is reduced to the
 * single material-index float it actually carried. The remaining attributes are
 * unchanged, so the format stays all-float and the vertex-to-fragment interface is
 * untouched; only the vertex input side shrinks, cutting chunk geometry memory by
 * {@code 64/36} (about 1.8x) so far more of the world fits in the geometry arena.
 *
 * <p>The layout is fixed rather than dynamically composed: a stable stride lets the
 * geometry pipeline and every addon shader agree on attribute locations without
 * renegotiation, which is what keeps the hot path allocation-free.
 */
public final class VertexLayout {

    private VertexLayout() {
    }

    /** Attribute location for {@code vec3} position. */
    public static final int LOC_POSITION = 0;

    /** Attribute location for {@code vec3} normal. */
    public static final int LOC_NORMAL = 1;

    /** Attribute location for {@code vec2} texture coordinate. */
    public static final int LOC_UV = 2;

    /** Attribute location for the {@code float} material index. */
    public static final int LOC_MATERIAL = 3;

    /** Number of {@code float} components per vertex (3+3+2+1). */
    public static final int FLOATS_PER_VERTEX = 9;

    /** Byte stride between consecutive vertices. */
    public static final int STRIDE_BYTES = FLOATS_PER_VERTEX * Float.BYTES;

    // ===============================================================
    // Attribute Byte Offsets
    // ===============================================================

    /** Byte offset of the position attribute within a vertex. */
    public static final int OFFSET_POSITION = 0;

    /** Byte offset of the normal attribute within a vertex. */
    public static final int OFFSET_NORMAL = 3 * Float.BYTES;

    /** Byte offset of the uv attribute within a vertex. */
    public static final int OFFSET_UV = 6 * Float.BYTES;

    /** Byte offset of the material-index attribute within a vertex. */
    public static final int OFFSET_MATERIAL = 8 * Float.BYTES;
}
