package engine.strata.client.render.entity.format;

import engine.strata.common.util.Vec3f;

import java.util.List;

/**
 * A faithful image of one {@code .strentity} file, in the file's own shape.
 *
 * <p><b>It interprets nothing.</b> Cuboids are still boxes, faces are still n-gons, the two
 * bone hierarchies are still separate lists, and indices are still indices. Turning that
 * into something the renderer can use is the baker's job, and keeping the two apart is what
 * stops a parsing bug and a baking bug looking like each other: the parse can be asserted
 * against the file format alone, with no opinion about what the runtime wants.
 *
 * <p>Short-lived by design — one exists between the reader and the baker and is discarded
 * once geometry is built, which is why the bulk arrays are plain {@code float[]} rather
 * than an object per vertex.
 *
 * @param version    the binary version from the header. {@link StrEntityReader} lists what
 *                   each revision changed.
 * @param skinId     the companion skin a v4.0 file named, {@code null} for every other
 *                   version. Recorded because this is a faithful image of the file, and
 *                   deliberately <em>not used</em>: a model naming its own skin cannot be
 *                   renamed without breaking and can never wear a second one, so the loader
 *                   resolves a skin from the model's own identifier instead.
 * @param groupBones the Bedrock-style bone hierarchy, parents before children.
 * @param cuboids    box elements, referenced by {@link RawElement}.
 * @param armatures  armature skeletons; empty for files older than v3.0.
 */
public record RawModel(
        int version,
        String modelId,
        String skinId,
        Vec3f boundsMin,
        Vec3f boundsMax,
        List<String> strings,
        List<RawTexture> textures,
        List<RawGroupBone> groupBones,
        List<RawMesh> meshes,
        List<RawCuboid> cuboids,
        List<RawArmature> armatures) {

    // ===============================================================
    // Element kinds
    // ===============================================================

    /** A group bone's child is a mesh. */
    public static final int ELEMENT_MESH = 0;

    /** A group bone's child is a cuboid. */
    public static final int ELEMENT_CUBOID = 1;

    /**
     * Whether this file carries armature skeletons, and so may carry weighted skinning.
     * Files before v3.0 never do.
     */
    public boolean hasArmatures() {
        return !armatures.isEmpty();
    }

    // ===============================================================
    // Records
    // ===============================================================

    /**
     * A texture slot: where its pixels are, and what grid its UVs are measured on.
     *
     * <p><b>Those are two different sizes and must not be conflated.</b> Blockbench authors
     * face UVs against a UV grid rather than against image pixels, so a 1024x1024 image may
     * be unwrapped on a 512x512 grid — two image pixels to the UV unit. Normalising by the
     * pixel size then halves every coordinate and the model samples a quarter of its own
     * atlas: geometry the right shape, textured from the wrong place, with whatever lands
     * in a blank region vanishing to the alpha test.
     *
     * <p>It goes unnoticed for as long as the two agree, which they do for any texture
     * unwrapped at its own resolution.
     *
     * @param name     the texture's key, which matches a key in the companion skin.
     * @param width    image width in pixels.
     * @param height   image height in pixels.
     * @param uvWidth  the UV grid's width; what face U coordinates are measured in.
     * @param uvHeight the UV grid's height; what face V coordinates are measured in.
     */
    public record RawTexture(String name, int width, int height, int uvWidth, int uvHeight) {

        /**
         * A texture whose UV grid is its pixel size — right for anything unwrapped at its
         * own resolution, and the only answer a file older than 510 can give, since it did
         * not record the grid.
         */
        public RawTexture(String name, int width, int height) {
            this(name, width, height, width, height);
        }
    }

    /**
     * One bone of the Bedrock-style hierarchy, which owns its geometry outright rather than
     * deforming it by weights.
     *
     * @param name        the bone's name, which is what an attachment binds to.
     * @param parentIndex index into {@link #groupBones()}, or {@code -1} for a root.
     * @param pivot       the point the bone rotates about.
     * @param rotation    rest rotation in Euler degrees.
     */
    public record RawGroupBone(
            String name,
            int parentIndex,
            Vec3f pivot,
            Vec3f rotation,
            boolean hidden,
            List<RawElement> elements) {
    }

    /**
     * A reference from a group bone to one piece of geometry.
     *
     * @param type {@link #ELEMENT_MESH} or {@link #ELEMENT_CUBOID}, which decides the list
     *             {@code index} is into.
     */
    public record RawElement(int type, int index) {
    }

    /**
     * A free-form mesh: arbitrary vertices and n-gon faces.
     *
     * @param textureIndex  index into {@link #textures()}.
     * @param origin        the mesh's origin, which its vertices are relative to.
     * @param rotation      rest rotation in Euler degrees.
     * @param smooth        whether normals should be averaged across shared edges.
     * @param armatureIndex index into {@link #armatures()}, or {@code -1} when a group bone
     *                      owns this mesh instead.
     * @param positions     vertex positions, three floats each, flat.
     * @param skin          per-vertex influences, parallel to the vertices, or empty when
     *                      this mesh is not skinned.
     */
    public record RawMesh(
            String name,
            int textureIndex,
            Vec3f origin,
            Vec3f rotation,
            boolean hidden,
            boolean smooth,
            int armatureIndex,
            float[] positions,
            List<RawFace> faces,
            List<List<RawInfluence>> skin) {

        public int vertexCount() {
            return positions.length / 3;
        }

        /**
         * Whether this mesh deforms with an armature rather than being carried rigidly by a
         * group bone.
         */
        public boolean isSkinned() {
            return armatureIndex >= 0 && !skin.isEmpty();
        }
    }

    /**
     * One n-gon face. UVs are per corner rather than per vertex, because a vertex shared
     * between two faces across a texture seam carries a different UV in each.
     *
     * <p>The two arrays are parallel: corner {@code i} uses vertex
     * {@code vertexIndices[i]} at {@code (uvs[i * 2], uvs[i * 2 + 1])}, in texture pixels.
     */
    public record RawFace(int[] vertexIndices, float[] uvs) {

        public int cornerCount() {
            return vertexIndices.length;
        }
    }

    /**
     * One bone's pull on one vertex, {@code boneIndex} being into the owning armature's
     * bone list and {@code weight} in {@code [0,1]}.
     *
     * <p>The exporter caps these at four per vertex, sorts them by weight and renormalises
     * them to sum to one, so they are read as authored rather than repaired here. Repairing
     * them would hide an exporter that had stopped doing so.
     */
    public record RawInfluence(int boneIndex, float weight) {
    }

    /**
     * A box element, with per-face UV rectangles.
     *
     * @param textureIndex index into {@link #textures()}.
     * @param origin       the point the cuboid rotates about.
     * @param rotation     rest rotation in Euler degrees.
     * @param from         the low corner, in model space.
     * @param to           the high corner, in model space.
     * @param inflate      uniform outward expansion applied to both corners.
     * @param faces        the faces that carry a texture; untextured ones are absent.
     */
    public record RawCuboid(
            String name,
            int textureIndex,
            Vec3f origin,
            Vec3f rotation,
            Vec3f from,
            Vec3f to,
            float inflate,
            boolean hidden,
            List<RawCuboidFace> faces) {
    }

    /**
     * One face of a cuboid, its UV rectangle in texture pixels.
     *
     * @param faceId   the exporter's face order: {@code 0} north, {@code 1} south,
     *                 {@code 2} east, {@code 3} west, {@code 4} up, {@code 5} down.
     * @param rotation UV rotation in degrees, one of 0, 90, 180, 270.
     */
    public record RawCuboidFace(
            int faceId, float u1, float v1, float u2, float v2, int rotation) {
    }

    /**
     * An armature: a skeleton whose bones deform meshes by weight.
     *
     * @param origin               the armature's origin in model space.
     * @param parentGroupBoneIndex the group bone this armature hangs from, or {@code -1}
     *                             when it is a root. Always {@code -1} for v3.0 files,
     *                             which had no such field.
     * @param bones                the bones, parents before children.
     */
    public record RawArmature(
            String name,
            Vec3f origin,
            int parentGroupBoneIndex,
            boolean physics,
            List<RawBone> bones) {
    }

    /**
     * One armature bone.
     *
     * @param name             the bone's name, which clips and attachments target.
     * @param parentIndex      index into the owning armature's bones, or {@code -1}.
     * @param head             the bone's origin.
     * @param rotation         rest rotation in Euler degrees.
     * @param length           the bone's length, for display and for deriving a tail.
     * @param hidden           whether the exporter had this bone hidden.
     */
    public record RawBone(
            String name,
            int parentIndex,
            Vec3f head,
            Vec3f rotation,
            float length,
            boolean hidden) {
    }
}
