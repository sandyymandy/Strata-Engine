package engine.helios.rendering.rendering.mesh;

// ===============================================================
// SkinnedVertexLayout
// ===============================================================

/**
 * The interleaved per-vertex layout for geometry deformed by a bone palette.
 *
 * <pre>
 *   location 0 : vec3   position     (12 bytes)
 *   location 1 : vec3   normal       (12 bytes)
 *   location 2 : vec2   uv           ( 8 bytes)
 *   location 3 : float  material     ( 4 bytes)
 *   location 4 : uint   boneIndices  ( 4 bytes)  // four u8
 *   location 5 : uint   boneWeights  ( 4 bytes)  // four unorm8
 * </pre>
 *
 * <p>This is a second layout beside {@link VertexLayout} rather than a widening
 * of it. The shared 36-byte stride was compacted from 64 so that far more world
 * fits in the geometry arena, and four bytes of bone data on every voxel vertex
 * would undo that for geometry that has no bones.
 *
 * <p>Weights are normalised bytes because the bake guarantees they sum to one,
 * and eight bits of precision on a blend weight is not visible. Indices are
 * plain bytes, which caps a model at {@value #MAX_BONE_INDEX} bones &mdash; far
 * above any rig the exporter produces.
 *
 * <p>Nothing here describes a stride to a mesh: {@link MeshData} is an opaque
 * byte buffer and the stride lives in the pipeline's vertex input state, so a
 * skinned mesh uploads through exactly the same path an unskinned one does.
 */
public final class SkinnedVertexLayout {

    private SkinnedVertexLayout() {
    }

    /** Attribute location for {@code vec3} position. */
    public static final int LOC_POSITION = 0;

    /** Attribute location for {@code vec3} normal. */
    public static final int LOC_NORMAL = 1;

    /** Attribute location for {@code vec2} texture coordinate. */
    public static final int LOC_UV = 2;

    /** Attribute location for the {@code float} material index. */
    public static final int LOC_MATERIAL = 3;

    /** Attribute location for the four packed bone indices. */
    public static final int LOC_BONE_INDICES = 4;

    /** Attribute location for the four packed bone weights. */
    public static final int LOC_BONE_WEIGHTS = 5;

    /** Influences blended per vertex, matching {@code EntityModel}. */
    public static final int INFLUENCES_PER_VERTEX = 4;

    /** The largest bone index a vertex can name, given one byte per influence. */
    public static final int MAX_BONE_INDEX = 255;

    /** Byte stride between consecutive vertices: 9 floats plus two packed words. */
    public static final int STRIDE_BYTES = 9 * Float.BYTES + 2 * Integer.BYTES;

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

    /** Byte offset of the packed bone indices within a vertex. */
    public static final int OFFSET_BONE_INDICES = 9 * Float.BYTES;

    /** Byte offset of the packed bone weights within a vertex. */
    public static final int OFFSET_BONE_WEIGHTS = 9 * Float.BYTES + Integer.BYTES;

    // ===============================================================
    // Packing
    // ===============================================================

    /**
     * Packs four bone indices into one word, influence 0 in the low byte.
     *
     * @param indices the source array.
     * @param offset  the index of influence 0 within it.
     * @return the packed word.
     * @throws IllegalArgumentException if an index cannot be held in a byte.
     */
    public static int packIndices(int[] indices, int offset) {
        int packed = 0;
        for (int i = 0; i < INFLUENCES_PER_VERTEX; i++) {
            int index = indices[offset + i];
            if (index < 0 || index > MAX_BONE_INDEX) {
                throw new IllegalArgumentException(
                        "Bone index " + index + " does not fit the skinned vertex layout, "
                                + "which holds " + (MAX_BONE_INDEX + 1) + " bones");
            }
            packed |= index << (i * 8);
        }
        return packed;
    }

    /**
     * Packs four weights into one word as normalised bytes, influence 0 in the
     * low byte.
     *
     * <p>Each weight is rounded to the nearest 1/255 and clamped, so a set that
     * summed to one before packing can be up to two ulps off afterwards. The
     * shader does not renormalise: the error is below what eight bits of colour
     * would show.
     *
     * @param weights the source array.
     * @param offset  the index of influence 0 within it.
     * @return the packed word.
     */
    public static int packWeights(float[] weights, int offset) {
        int packed = 0;
        for (int i = 0; i < INFLUENCES_PER_VERTEX; i++) {
            float weight = weights[offset + i];
            int quantised = Math.round(Math.min(1.0f, Math.max(0.0f, weight)) * 255.0f);
            packed |= quantised << (i * 8);
        }
        return packed;
    }

    /**
     * Reads one influence's bone index back out of a packed word.
     *
     * @param packed    the word from {@link #packIndices}.
     * @param influence which of the four to read.
     * @return the bone index.
     */
    public static int unpackIndex(int packed, int influence) {
        return (packed >>> (influence * 8)) & 0xFF;
    }

    /**
     * Reads one influence's weight back out of a packed word.
     *
     * @param packed    the word from {@link #packWeights}.
     * @param influence which of the four to read.
     * @return the weight, in {@code [0,1]}.
     */
    public static float unpackWeight(int packed, int influence) {
        return ((packed >>> (influence * 8)) & 0xFF) / 255.0f;
    }
}
