package engine.strata.client.render.entity.model;

import engine.strata.common.util.Vec3f;

import java.util.List;

// ===============================================================
// EntityModel
// ===============================================================

/**
 * A baked model: geometry the renderer can upload, and the skeleton that poses it.
 *
 * <p>Everything here is in <b>blocks</b> and in the model's own authored space,
 * with no pose applied. A vertex reaches world space by way of its bone's
 * matrix, and which matrix that is depends on the bone's kind &mdash; see
 * {@link Skeleton}. Keeping the baked form un-posed is what lets one upload
 * serve every instance of a model: three hundred players share these vertices
 * and differ only in their palettes.
 *
 * <h2>Why parallel arrays</h2>
 *
 * <p>Attributes are held as parallel primitive arrays rather than an array of
 * vertex objects, and deliberately <em>not</em> pre-interleaved into a GPU
 * layout. Two layouts consume this: the existing 36-byte
 * {@code VertexLayout} for the unskinned path, and the wider skinned layout the
 * batched path will add. Baking into either one would make the other a
 * conversion, so the bake stops one step short and lets each emitter interleave
 * what it needs.
 *
 * @param modelId     the identifier the exporter wrote, informational.
 * @param skinId      the companion skin's identifier, or {@code null}.
 * @param skeleton    both bone hierarchies, flattened and poseable.
 * @param textures    the model's texture slots, in the order parts index them.
 * @param positions   three floats per vertex, in blocks, authored space.
 * @param normals     three floats per vertex, unit length.
 * @param uvs         two floats per vertex, normalised into {@code [0,1]}.
 * @param boneIndices four per vertex, indexing {@link #skeleton}; unused slots
 *                    repeat the first, so a shader needs no branch.
 * @param boneWeights four per vertex, summing to one.
 * @param indices     triangle indices into the vertex arrays.
 * @param parts       one entry per authored element, in index order.
 * @param boundsMin   the lower bound of the model at rest, in blocks.
 * @param boundsMax   the upper bound of the model at rest, in blocks.
 */
public record EntityModel(
        String modelId,
        String skinId,
        Skeleton skeleton,
        List<TextureSlot> textures,
        float[] positions,
        float[] normals,
        float[] uvs,
        int[] boneIndices,
        float[] boneWeights,
        int[] indices,
        List<ModelPart> parts,
        Vec3f boundsMin,
        Vec3f boundsMax) {

    /** Influences per vertex, which is what the exporter caps at and the GPU expects. */
    public static final int INFLUENCES_PER_VERTEX = 4;

    /** @return how many vertices this model holds. */
    public int vertexCount() {
        return positions.length / 3;
    }

    /** @return how many triangles this model draws. */
    public int triangleCount() {
        return indices.length / 3;
    }

    /**
     * One texture the model samples, named as the companion skin names it.
     *
     * <p>Both sizes are kept after baking even though UVs are already normalised,
     * because they are the only record of what the UVs were normalised
     * <em>by</em> &mdash; the first thing worth checking when a texture looks
     * stretched, or when part of a model is textured from the wrong place.
     *
     * <p>The two are not the same number. Pixels are what the image holds; the UV
     * grid is what face coordinates were measured against, and a texture unwrapped
     * at half its own resolution has a grid half its pixel size.
     *
     * @param name     the texture key, matching an entry in the skin file.
     * @param width    image width in pixels.
     * @param height   image height in pixels.
     * @param uvWidth  the UV grid width the model's U coordinates were measured in.
     * @param uvHeight the UV grid height the model's V coordinates were measured in.
     */
    public record TextureSlot(String name, int width, int height, int uvWidth, int uvHeight) {
    }
}
