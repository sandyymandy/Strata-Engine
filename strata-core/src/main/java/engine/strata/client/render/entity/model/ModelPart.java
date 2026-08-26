package engine.strata.client.render.entity.model;

// ===============================================================
// ModelPart
// ===============================================================

/**
 * One drawable run of a baked model's index buffer.
 *
 * <p>A part is one authored element &mdash; a cuboid or a mesh &mdash; rather
 * than a batch of everything sharing a texture. That granularity is what the
 * later systems need: a part is the unit an attachment adds, the unit a
 * visibility mask hides, and the unit an indirect draw command describes. Parts
 * that happen to share a texture cost nothing extra to draw, because the
 * bindless material system routes per vertex and never rebinds.
 *
 * @param name         the authored element's name, for diagnostics.
 * @param indexOffset  where this part's indices begin.
 * @param indexCount   how many indices it spans; always a multiple of three.
 * @param textureIndex which of the model's textures it samples.
 * @param boneIndex    the bone that carries it rigidly, or {@code -1} when its
 *                     vertices are weighted across an armature instead.
 * @param hidden       whether the exporter had this element hidden.
 */
public record ModelPart(
        String name,
        int indexOffset,
        int indexCount,
        int textureIndex,
        int boneIndex,
        boolean hidden) {

    /** @return how many triangles this part draws. */
    public int triangleCount() {
        return indexCount / 3;
    }

    /**
     * @return {@code true} when this part is carried rigidly by a single bone,
     *         which is every cuboid and every mesh owned by a group bone.
     */
    public boolean isRigid() {
        return boneIndex >= 0;
    }
}
