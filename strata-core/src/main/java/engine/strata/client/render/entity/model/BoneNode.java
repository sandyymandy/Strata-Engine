package engine.strata.client.render.entity.model;

import engine.strata.common.util.Vec3f;

// ===============================================================
// BoneNode
// ===============================================================

/**
 * One node of a baked skeleton, of either kind.
 *
 * <p>Group bones and armature bones stay distinguishable here, because what
 * drives them and how geometry binds to them genuinely differ &mdash; see
 * {@link Kind}. What they share is this shape: a name, a parent, a pivot and a
 * rest rotation, which is everything the tree walk needs. The walk therefore
 * treats every node identically, and the kind matters only to the code that
 * decides what a node's rotation should be.
 *
 * <p>Positions are in blocks. The authored file is in model units and
 * {@link engine.strata.client.render.RenderUtils} converts once, at bake.
 *
 * @param name             the bone's name, which clips and attachments target.
 * @param parentIndex      index into the owning skeleton, or {@code -1} for a root.
 *                         Always less than this node's own index.
 * @param kind             which hierarchy this node came from.
 * @param pivot            the point the bone rotates about, in blocks, absolute
 *                         within the model rather than relative to the parent.
 * @param restRotation     the rotation the model is authored in, Euler degrees.
 * @param length           the bone's length in blocks; armature bones only, and
 *                         {@code 0} for group bones, which have no such concept.
 * @param hidden           whether the exporter had this bone hidden.
 * @param physicsSimulated whether this bone is simulated rather than posed, which is a
 *                         property of the armature it belongs to rather than of the bone:
 *                         a whole armature is either animation-driven or it is not.
 *                         Always {@code false} for a group bone.
 */
public record BoneNode(
        String name,
        int parentIndex,
        Kind kind,
        Vec3f pivot,
        Vec3f restRotation,
        float length,
        boolean hidden,
        boolean physicsSimulated) {

    /**
     * Which of the two authored hierarchies a node came from.
     *
     * <p>Kept rather than flattened. A group bone carries its geometry outright
     * and moves it rigidly; an armature bone deforms a mesh across a joint by
     * weight. Collapsing them would give every rigid cuboid a weight table it
     * does not need, or lose smooth deformation entirely &mdash; and the two are
     * posed by different things, with armature bones additionally driven by bone
     * physics where the model asks for it.
     *
     * <p>The distinction stops at the GPU, which sees only a palette of matrices
     * and per-vertex indices into it.
     */
    public enum Kind {

        /**
         * A Bedrock-style bone. Its transform is a rotation about its own pivot,
         * which is the identity when the rotation is zero &mdash; so geometry
         * authored in absolute model space needs no inverse bind matrix.
         */
        GROUP,

        /**
         * An armature bone. Deforms meshes by per-vertex weights, and so does
         * need an inverse bind matrix to take a vertex out of bind pose before
         * the posed transform is applied.
         */
        ARMATURE
    }

    /** @return {@code true} when this node is a root of its hierarchy. */
    public boolean isRoot() {
        return parentIndex < 0;
    }
}
