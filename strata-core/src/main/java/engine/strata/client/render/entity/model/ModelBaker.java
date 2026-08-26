package engine.strata.client.render.entity.model;

import engine.strata.client.render.RenderUtils;
import engine.strata.client.render.entity.format.EntityModelFormatException;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawCuboid;
import engine.strata.client.render.entity.format.RawModel.RawCuboidFace;
import engine.strata.client.render.entity.format.RawModel.RawElement;
import engine.strata.client.render.entity.format.RawModel.RawFace;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.RawModel.RawInfluence;
import engine.strata.client.render.entity.format.RawModel.RawMesh;
import engine.strata.client.render.entity.format.RawModel.RawTexture;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3f;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// ModelBaker
// ===============================================================

/**
 * Turns a parsed {@link RawModel} into geometry the renderer can upload.
 *
 * <p>The file's shape and the runtime's shape are not the same shape, and this
 * is where they part. Cuboids stop being boxes and become triangles; n-gons are
 * triangulated; UVs stop being texture pixels and become {@code [0,1]}; model
 * units become blocks; and every vertex gains the bone binding that will move
 * it. None of that is reversible, which is exactly why parsing does none of it
 * &mdash; a parsing bug and a baking bug look nothing alike, and each is found
 * against its own layer.
 *
 * <h2>What a vertex carries</h2>
 *
 * <p>Every vertex leaves here with four bone influences, whether or not it needs
 * them. Geometry owned by a group bone is bound rigidly &mdash; one bone, weight
 * one, the remaining slots repeating that bone at weight zero &mdash; so the
 * shader blends four influences unconditionally and never branches on whether a
 * model happens to be skinned. A rigid model pays three multiply-adds per vertex
 * for the privilege of not having a second pipeline.
 *
 * <h2>Faces the exporter left out</h2>
 *
 * <p>A cuboid writes only the faces that carry a texture. An untextured face is
 * absent from the file and is absent from the bake, which is the authored
 * intent: the exporter drops a face whose texture is null, and that is how a
 * modeller hides the inside of something.
 */
public final class ModelBaker {

    private static final Logger LOG = CoreLogger.get(ModelBaker.class);

    /**
     * Cuboid faces, in the order the exporter numbers them, each with the axis it
     * faces and the four corners that describe it.
     *
     * <p>Corner order is top-left, bottom-left, bottom-right, top-right as seen
     * from <em>outside</em> the box, which makes the winding consistently
     * counter-clockwise and every face normal point outward. Each corner is
     * encoded as three bits selecting the high or low bound on each axis.
     */
    private enum CuboidFace {

        /** Faces {@code -Z}; seen from outside, screen right runs {@code -X}. */
        NORTH(0, 0, -1, 0b110, 0b100, 0b000, 0b010),

        /** Faces {@code +Z}; screen right runs {@code +X}. */
        SOUTH(0, 0, 1, 0b011, 0b001, 0b101, 0b111),

        /** Faces {@code +X}; screen right runs {@code -Z}. */
        EAST(1, 0, 0, 0b111, 0b101, 0b100, 0b110),

        /** Faces {@code -X}; screen right runs {@code +Z}. */
        WEST(-1, 0, 0, 0b010, 0b000, 0b001, 0b011),

        /** Faces {@code +Y}; screen right runs {@code +X}, screen up runs {@code -Z}. */
        UP(0, 1, 0, 0b010, 0b011, 0b111, 0b110),

        /** Faces {@code -Y}; screen right runs {@code +X}, screen up runs {@code +Z}. */
        DOWN(0, -1, 0, 0b001, 0b000, 0b100, 0b101);

        private final float normalX;
        private final float normalY;
        private final float normalZ;
        private final int[] corners;

        CuboidFace(int nx, int ny, int nz,
                   int topLeft, int bottomLeft, int bottomRight, int topRight) {
            this.normalX = nx;
            this.normalY = ny;
            this.normalZ = nz;
            this.corners = new int[] {topLeft, bottomLeft, bottomRight, topRight};
        }

        static final CuboidFace[] BY_ID = values();
    }

    private final RawModel raw;
    private final String source;
    private final Skeleton skeleton;

    private final FloatList positions = new FloatList();
    private final FloatList normals = new FloatList();
    private final FloatList uvs = new FloatList();
    private final IntList boneIndices = new IntList();
    private final FloatList boneWeights = new FloatList();
    private final IntList indices = new IntList();
    private final List<ModelPart> parts = new ArrayList<>();
    private final Map<VertexKey, Integer> vertexCache = new HashMap<>();

    /** Mesh name to how many of its vertices no bone claims; reported once at the end. */
    private final Map<String, Integer> unweighted = new LinkedHashMap<>();

    private ModelBaker(RawModel raw, String source, Skeleton skeleton) {
        this.raw = raw;
        this.source = source;
        this.skeleton = skeleton;
    }

    // ===============================================================
    // Entry point
    // ===============================================================

    /**
     * Bakes a parsed model.
     *
     * @param raw    the parsed file.
     * @param source the file's name, quoted in any error.
     * @return geometry and a skeleton, ready to upload.
     * @throws EntityModelFormatException if the model's references do not resolve.
     */
    public static EntityModel bake(RawModel raw, String source) {
        Skeleton skeleton = Skeleton.from(raw, source);
        ModelBaker baker = new ModelBaker(raw, source, skeleton);
        return baker.run();
    }

    private EntityModel run() {
        boolean[] meshTaken = new boolean[raw.meshes().size()];

        /*
         * Geometry is reached through the bone that owns it rather than by walking the
         * element lists, because ownership is the only thing that says which bone moves
         * it. An element referenced by no bone would otherwise bake as unmovable
         * geometry stuck at the model origin.
         */
        for (int b = 0; b < raw.groupBones().size(); b++) {
            RawGroupBone bone = raw.groupBones().get(b);
            for (RawElement element : bone.elements()) {
                switch (element.type()) {
                    case RawModel.ELEMENT_CUBOID -> bakeCuboid(requireCuboid(element, bone), b);
                    case RawModel.ELEMENT_MESH -> {
                        RawMesh mesh = requireMesh(element, bone);
                        meshTaken[element.index()] = true;
                        bakeMesh(mesh, b);
                    }
                    default -> throw new EntityModelFormatException("\"" + source
                            + "\" has bone \"" + bone.name() + "\" naming element kind "
                            + element.type() + "; only meshes and cuboids exist");
                }
            }
        }

        /*
         * What is left is owned by an armature, which the exporter deliberately does not
         * also list under a group bone. Anything left that is not skinned either is an
         * element no bone claims, which would silently never move.
         */
        for (int m = 0; m < raw.meshes().size(); m++) {
            if (meshTaken[m]) {
                continue;
            }
            RawMesh mesh = raw.meshes().get(m);
            if (mesh.isSkinned()) {
                /*
                 * A weighted mesh that turns out to name one bone is rigid after all, and
                 * saying so is what lets it animate: a part with a bone is drawn through
                 * that bone's posed matrix, while a genuinely weighted one waits for a
                 * palette the vertex shader can blend against. Whole limbs and hair
                 * strands are commonly painted to a single bone, and freezing them in
                 * their rest pose for want of a second one would be a strange thing to
                 * do to them.
                 */
                bakeMesh(mesh, soleBone(mesh));
            } else {
                LOG.warn("Mesh '{}' in {} is owned by no bone and carries no weights; "
                        + "it will not move with the model", mesh.name(), source);
                bakeMesh(mesh, 0);
            }
        }

        unweighted.forEach((mesh, count) -> LOG.warn(
                "Mesh '{}' in {} has {} vertex(es) weighted to no bone; they are bound to "
                + "the bone the armature hangs off and will not deform", mesh, source, count));

        float[] bakedPositions = positions.toArray();
        int[] bakedBones = boneIndices.toArray();
        float[] bakedWeights = boneWeights.toArray();
        Vec3f[] bounds = restBounds(bakedPositions, bakedBones, bakedWeights);

        EntityModel model = new EntityModel(
                raw.modelId(),
                raw.skinId(),
                skeleton,
                bakeTextures(),
                bakedPositions,
                normals.toArray(),
                uvs.toArray(),
                bakedBones,
                bakedWeights,
                indices.toArray(),
                List.copyOf(parts),
                bounds[0],
                bounds[1]);

        LOG.debug("Baked {}: {} vertices, {} triangles, {} part(s), {} bone(s)",
                source, model.vertexCount(), model.triangleCount(),
                model.parts().size(), skeleton.size());
        return model;
    }

    /**
     * Measures the model where it actually sits at rest, rather than trusting the
     * bounding box in the header.
     *
     * <p>The exporter computes that box from raw cube corners and mesh vertices
     * with <em>no bone transform applied</em>, so it describes the model
     * un-posed. Any bone carrying a rest rotation moves its geometry outside it:
     * the player model's arms are angled 12.5 degrees at the shoulder and reach
     * about 0.16 blocks wider than the header claims on each side.
     *
     * <p>That understatement matters because these bounds are what frustum
     * culling tests. Too small a box does not draw a smaller model &mdash; it
     * stops drawing the whole model slightly too early, so an entity's arms pop
     * out of existence at the edge of the screen while its body is still visible.
     *
     * <p>Vertices are blended across their influences exactly as the shader
     * blends them &mdash; each bone's rest matrix against its inverse bind, which
     * is the identity for a group bone and cancels the rest matrix for an
     * armature one &mdash; so the box measures the geometry that is really drawn.
     * Leaving the inverse bind out measures armature-weighted geometry with its
     * rest transform applied twice, and culls the model against a box it is not
     * in.
     */
    private Vec3f[] restBounds(float[] bakedPositions, int[] bones, float[] weights) {
        Matrix4f[] rest = skeleton.restWorldMatrices();
        Matrix4f[] inverseBind = skeleton.inverseBindMatrices();
        Matrix4f skinning = new Matrix4f();
        if (bakedPositions.length == 0) {
            return new Vec3f[] {new Vec3f(0, 0, 0), new Vec3f(0, 0, 0)};
        }

        Vector3f low = new Vector3f(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE);
        Vector3f high = new Vector3f(-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE);
        Vector3f authored = new Vector3f();
        Vector3f blended = new Vector3f();
        Vector3f influenced = new Vector3f();

        for (int v = 0; v < bakedPositions.length / 3; v++) {
            authored.set(bakedPositions[v * 3], bakedPositions[v * 3 + 1],
                    bakedPositions[v * 3 + 2]);
            blended.zero();
            for (int i = 0; i < EntityModel.INFLUENCES_PER_VERTEX; i++) {
                float weight = weights[v * EntityModel.INFLUENCES_PER_VERTEX + i];
                if (weight == 0.0f) {
                    continue;
                }
                int bone = bones[v * EntityModel.INFLUENCES_PER_VERTEX + i];
                influenced.set(authored);
                rest[bone].mul(inverseBind[bone], skinning).transformPosition(influenced);
                blended.add(influenced.mul(weight));
            }
            low.min(blended);
            high.max(blended);
        }

        return new Vec3f[] {
                new Vec3f(low.x, low.y, low.z),
                new Vec3f(high.x, high.y, high.z)};
    }

    private List<EntityModel.TextureSlot> bakeTextures() {
        List<EntityModel.TextureSlot> slots = new ArrayList<>(raw.textures().size());
        for (RawTexture texture : raw.textures()) {
            slots.add(new EntityModel.TextureSlot(
                    texture.name(), texture.width(), texture.height(),
                    texture.uvWidth(), texture.uvHeight()));
        }
        return List.copyOf(slots);
    }

    // ===============================================================
    // Cuboids
    // ===============================================================

    /**
     * Expands one box into triangles.
     *
     * <p>Inflation is applied in authored units before conversion, because it is
     * an authored quantity: it is how a modeller makes one layer sit just outside
     * another without moving its corners.
     */
    private void bakeCuboid(RawCuboid cuboid, int boneIndex) {
        int start = indices.size();

        float inflate = cuboid.inflate();
        float[] low = {
                RenderUtils.toBlocks(cuboid.from().getX() - inflate),
                RenderUtils.toBlocks(cuboid.from().getY() - inflate),
                RenderUtils.toBlocks(cuboid.from().getZ() - inflate)};
        float[] high = {
                RenderUtils.toBlocks(cuboid.to().getX() + inflate),
                RenderUtils.toBlocks(cuboid.to().getY() + inflate),
                RenderUtils.toBlocks(cuboid.to().getZ() + inflate)};

        Vec3f origin = RenderUtils.toBlocks(cuboid.origin());
        Matrix4f rotation = rotationAbout(cuboid.rotation());
        RawTexture texture = requireTexture(cuboid.textureIndex(), cuboid.name());

        int[] rigidBones = {boneIndex, boneIndex, boneIndex, boneIndex};
        float[] rigidWeights = {1.0f, 0.0f, 0.0f, 0.0f};

        for (RawCuboidFace face : cuboid.faces()) {
            CuboidFace geometry = CuboidFace.BY_ID[face.faceId()];
            float[][] uvCorners = cuboidFaceUvs(face, texture);

            int[] quad = new int[4];
            for (int c = 0; c < 4; c++) {
                int corner = geometry.corners[c];
                Vector3f position = new Vector3f(
                        (corner & 0b100) != 0 ? high[0] : low[0],
                        (corner & 0b010) != 0 ? high[1] : low[1],
                        (corner & 0b001) != 0 ? high[2] : low[2]);
                Vector3f normal = new Vector3f(
                        geometry.normalX, geometry.normalY, geometry.normalZ);

                applyRotation(rotation, origin, position, normal);
                quad[c] = vertex(position, normal, uvCorners[c][0], uvCorners[c][1],
                        rigidBones, rigidWeights, cuboid.textureIndex());
            }
            emitQuad(quad);
        }

        parts.add(new ModelPart(cuboid.name(), start, indices.size() - start,
                cuboid.textureIndex(), boneIndex, cuboid.hidden()));
    }

    /**
     * Maps a face's UV rectangle onto its four corners, honouring the authored
     * rotation.
     *
     * <p>The rectangle's corners are taken as top-left, bottom-left, bottom-right
     * and top-right, matching the geometry corner order, and a rotation shifts
     * which one lands where. Rotation is a quarter-turn count, so it can only be
     * right or wrong by a whole face &mdash; visible immediately on a textured
     * box, and invisible in any arithmetic.
     */
    private static float[][] cuboidFaceUvs(RawCuboidFace face, RawTexture texture) {
        float u1 = face.u1() / texture.uvWidth();
        float v1 = face.v1() / texture.uvHeight();
        float u2 = face.u2() / texture.uvWidth();
        float v2 = face.v2() / texture.uvHeight();

        float[][] corners = {{u1, v1}, {u1, v2}, {u2, v2}, {u2, v1}};
        int steps = Math.floorMod(face.rotation() / 90, 4);
        if (steps == 0) {
            return corners;
        }
        float[][] rotated = new float[4][];
        for (int c = 0; c < 4; c++) {
            rotated[c] = corners[(c + steps) % 4];
        }
        return rotated;
    }

    // ===============================================================
    // Meshes
    // ===============================================================

    /**
     * Triangulates one mesh.
     *
     * <p>Vertices are authored relative to the mesh's own origin and the mesh's
     * rotation turns about it, so a vertex reaches model space as
     * {@code origin + R(vertex)}.
     *
     * @param boneIndex the group bone carrying this mesh rigidly, or {@code -1}
     *                  when its vertices are weighted across an armature.
     */
    private void bakeMesh(RawMesh mesh, int boneIndex) {
        int start = indices.size();

        Vec3f origin = RenderUtils.toBlocks(mesh.origin());
        Matrix4f rotation = rotationAbout(mesh.rotation());
        RawTexture texture = requireTexture(mesh.textureIndex(), mesh.name());

        Vector3f[] vertices = meshPositions(mesh, origin, rotation);
        Vector3f[] vertexNormals = mesh.smooth()
                ? smoothNormals(mesh, vertices)
                : null;

        for (RawFace face : mesh.faces()) {
            Vector3f faceNormal = faceNormal(vertices, face.vertexIndices());

            int[] corners = new int[face.cornerCount()];
            for (int c = 0; c < face.cornerCount(); c++) {
                int sourceVertex = face.vertexIndices()[c];
                Vector3f normal = vertexNormals != null
                        ? vertexNormals[sourceVertex]
                        : faceNormal;

                int[] bones = new int[EntityModel.INFLUENCES_PER_VERTEX];
                float[] weights = new float[EntityModel.INFLUENCES_PER_VERTEX];
                fillInfluences(mesh, sourceVertex, boneIndex, bones, weights);

                corners[c] = vertex(vertices[sourceVertex], normal,
                        face.uvs()[c * 2] / texture.uvWidth(),
                        face.uvs()[c * 2 + 1] / texture.uvHeight(),
                        bones, weights, mesh.textureIndex());
            }
            emitFan(corners);
        }

        parts.add(new ModelPart(mesh.name(), start, indices.size() - start,
                mesh.textureIndex(), boneIndex, mesh.hidden()));
    }

    private static Vector3f[] meshPositions(RawMesh mesh, Vec3f origin, Matrix4f rotation) {
        Vector3f[] out = new Vector3f[mesh.vertexCount()];
        for (int v = 0; v < out.length; v++) {
            Vector3f position = new Vector3f(
                    RenderUtils.toBlocks(mesh.positions()[v * 3]),
                    RenderUtils.toBlocks(mesh.positions()[v * 3 + 1]),
                    RenderUtils.toBlocks(mesh.positions()[v * 3 + 2]));
            rotation.transformPosition(position);
            out[v] = position.add(origin.getX(), origin.getY(), origin.getZ());
        }
        return out;
    }

    /**
     * Averages face normals at every vertex a face shares.
     *
     * <p>Only for meshes the exporter marked smooth. Flat shading is not the
     * absence of this &mdash; it is each corner taking its own face's normal,
     * which is what keeps a hard edge hard, and averaging across one would round
     * it off.
     */
    private static Vector3f[] smoothNormals(RawMesh mesh, Vector3f[] vertices) {
        Vector3f[] accumulated = new Vector3f[mesh.vertexCount()];
        for (int v = 0; v < accumulated.length; v++) {
            accumulated[v] = new Vector3f();
        }
        for (RawFace face : mesh.faces()) {
            Vector3f normal = faceNormal(vertices, face.vertexIndices());
            for (int index : face.vertexIndices()) {
                accumulated[index].add(normal);
            }
        }
        for (Vector3f normal : accumulated) {
            if (normal.lengthSquared() > 1.0e-12f) {
                normal.normalize();
            } else {
                normal.set(0.0f, 1.0f, 0.0f);
            }
        }
        return accumulated;
    }

    /**
     * The normal of a face, from the first corner that is not degenerate.
     *
     * <p>A collapsed first triangle &mdash; two corners at one point &mdash;
     * gives a zero cross product, so the search continues rather than emitting a
     * zero normal that would shade the whole face black.
     */
    private static Vector3f faceNormal(Vector3f[] vertices, int[] corners) {
        Vector3f origin = vertices[corners[0]];
        for (int c = 1; c + 1 < corners.length; c++) {
            Vector3f edgeA = new Vector3f(vertices[corners[c]]).sub(origin);
            Vector3f edgeB = new Vector3f(vertices[corners[c + 1]]).sub(origin);
            Vector3f normal = edgeA.cross(edgeB);
            if (normal.lengthSquared() > 1.0e-12f) {
                return normal.normalize();
            }
        }
        return new Vector3f(0.0f, 1.0f, 0.0f);
    }

    /**
     * Fills a vertex's four influences, from weights when it has them and from
     * its owning bone when it does not.
     *
     * <p>Unused slots repeat the first bone at zero weight rather than naming
     * bone zero, so a shader that blends all four unconditionally adds nothing,
     * and an index it reads is always one this model has.
     */
    private void fillInfluences(RawMesh mesh, int vertex, int boneIndex,
                                int[] bones, float[] weights) {
        if (boneIndex >= 0 || !mesh.isSkinned()) {
            Arrays.fill(bones, Math.max(boneIndex, 0));
            weights[0] = 1.0f;
            return;
        }

        List<RawInfluence> influences = mesh.skin().get(vertex);
        if (influences.isEmpty()) {
            /*
             * A vertex the weight brush never reached. Blockbench draws it where it was
             * authored and simply does not deform it, so refusing the model over one was
             * the engine inventing a rule the editor does not have - and an author who
             * left a fold of cloth unpainted lost the whole entity to it.
             *
             * Bound rigidly to whatever the armature hangs off instead, which is the
             * frame the vertex is already sitting in: it then moves with the model and
             * stays put while the armature deforms around it, exactly as the editor
             * shows.
             */
            unweighted.merge(mesh.name(), 1, Integer::sum);
            Arrays.fill(bones, unweightedAnchor(mesh));
            weights[0] = 1.0f;
            return;
        }
        if (influences.size() > EntityModel.INFLUENCES_PER_VERTEX) {
            throw new EntityModelFormatException("\"" + source + "\" has mesh \"" + mesh.name()
                    + "\" vertex " + vertex + " weighted to " + influences.size()
                    + " bones; the exporter caps influences at "
                    + EntityModel.INFLUENCES_PER_VERTEX);
        }

        int first = skeleton.armatureBone(mesh.armatureIndex(), influences.get(0).boneIndex());
        Arrays.fill(bones, first);
        for (int i = 0; i < influences.size(); i++) {
            RawInfluence influence = influences.get(i);
            bones[i] = skeleton.armatureBone(mesh.armatureIndex(), influence.boneIndex());
            weights[i] = influence.weight();
        }
    }

    /**
     * The one bone every vertex of a weighted mesh names, or {@code -1} when they do not
     * agree on one.
     *
     * <p>Full weight is required, not a majority: a vertex that is nine-tenths one bone
     * still bends towards the other tenth, and drawing it rigidly would quietly discard
     * the blend the author painted.
     */
    private int soleBone(RawMesh mesh) {
        int sole = -1;
        for (int vertex = 0; vertex < mesh.vertexCount(); vertex++) {
            List<RawInfluence> influences = mesh.skin().get(vertex);
            int bone;
            if (influences.isEmpty()) {
                bone = unweightedAnchor(mesh);
            } else if (influences.size() == 1 && influences.get(0).weight() >= 1.0f - 1.0e-4f) {
                bone = skeleton.armatureBone(mesh.armatureIndex(), influences.get(0).boneIndex());
            } else {
                return -1;
            }

            if (sole < 0) {
                sole = bone;
            } else if (sole != bone) {
                return -1;
            }
        }
        return sole;
    }

    /**
     * The bone an unweighted vertex hangs off: whatever the armature is parented to, or
     * the armature's own root when it is parented to nothing.
     *
     * <p>Not the armature's root bone by preference. Posing that root moves everything
     * weighted to it, and a vertex nobody weighted should stay where it was &mdash; which
     * is what the rigid frame above the armature gives.
     */
    private int unweightedAnchor(RawMesh mesh) {
        int root = skeleton.armatureBone(mesh.armatureIndex(), 0);
        int parent = skeleton.bone(root).parentIndex();
        return parent >= 0 ? parent : root;
    }

    // ===============================================================
    // Vertex emission
    // ===============================================================

    /**
     * Interns one vertex, returning its index.
     *
     * <p>Shared on the whole tuple rather than on position alone. Two corners at
     * one point are the same vertex only if they also agree about their normal,
     * their texture coordinate, their bones <em>and the image they sample</em>
     * &mdash; sharing across a UV seam smears the texture, sharing across a hard
     * edge rounds it off, and sharing across two textures would leave one of the
     * two parts drawn with the other's material.
     */
    private int vertex(Vector3f position, Vector3f normal, float u, float v,
                       int[] bones, float[] weights, int textureIndex) {
        VertexKey key = new VertexKey(
                position.x, position.y, position.z,
                normal.x, normal.y, normal.z,
                u, v,
                bones[0], bones[1], bones[2], bones[3],
                weights[0], weights[1], weights[2], weights[3],
                textureIndex);

        Integer existing = vertexCache.get(key);
        if (existing != null) {
            return existing;
        }

        int index = positions.size() / 3;
        positions.add(position.x).add(position.y).add(position.z);
        normals.add(normal.x).add(normal.y).add(normal.z);
        uvs.add(u).add(v);
        for (int i = 0; i < EntityModel.INFLUENCES_PER_VERTEX; i++) {
            boneIndices.add(bones[i]);
            boneWeights.add(weights[i]);
        }
        vertexCache.put(key, index);
        return index;
    }

    private void emitQuad(int[] quad) {
        indices.add(quad[0]).add(quad[1]).add(quad[2]);
        indices.add(quad[0]).add(quad[2]).add(quad[3]);
    }

    /**
     * Triangulates a face as a fan from its first corner.
     *
     * <p>Sufficient because the format's faces are convex by construction: the
     * exporter emits what Blockbench holds, and the player model is triangles and
     * quads only. A concave n-gon would fan incorrectly, which is why the corner
     * count is asserted rather than assumed.
     */
    private void emitFan(int[] corners) {
        for (int c = 1; c + 1 < corners.length; c++) {
            indices.add(corners[0]).add(corners[c]).add(corners[c + 1]);
        }
    }

    // ===============================================================
    // Shared helpers
    // ===============================================================

    /**
     * Builds a rotation matrix from Euler degrees, in the order
     * {@link Skeleton} documents.
     */
    private static Matrix4f rotationAbout(Vec3f degrees) {
        Matrix4f matrix = new Matrix4f();
        if (degrees.getX() != 0.0f || degrees.getY() != 0.0f || degrees.getZ() != 0.0f) {
            matrix.rotateZYX(
                    (float) Math.toRadians(degrees.getZ()),
                    (float) Math.toRadians(degrees.getY()),
                    (float) Math.toRadians(degrees.getX()));
        }
        return matrix;
    }

    /** Rotates a position about an origin, and its normal about nothing. */
    private static void applyRotation(Matrix4f rotation, Vec3f origin,
                                      Vector3f position, Vector3f normal) {
        position.sub(origin.getX(), origin.getY(), origin.getZ());
        rotation.transformPosition(position);
        position.add(origin.getX(), origin.getY(), origin.getZ());
        rotation.transformDirection(normal).normalize();
    }

    private RawCuboid requireCuboid(RawElement element, RawGroupBone bone) {
        if (element.index() >= raw.cuboids().size()) {
            throw new EntityModelFormatException("\"" + source + "\" has bone \"" + bone.name()
                    + "\" naming cuboid " + element.index() + " of " + raw.cuboids().size());
        }
        return raw.cuboids().get(element.index());
    }

    private RawMesh requireMesh(RawElement element, RawGroupBone bone) {
        if (element.index() >= raw.meshes().size()) {
            throw new EntityModelFormatException("\"" + source + "\" has bone \"" + bone.name()
                    + "\" naming mesh " + element.index() + " of " + raw.meshes().size());
        }
        return raw.meshes().get(element.index());
    }

    /**
     * Resolves an element's texture, which the UVs are normalised by.
     *
     * <p>Refused rather than defaulted: a substituted texture of the wrong size
     * does not produce a missing texture, it produces correct-looking geometry
     * with every UV scaled by the ratio between two grids.
     */
    private RawTexture requireTexture(int index, String element) {
        if (index < 0 || index >= raw.textures().size()) {
            throw new EntityModelFormatException("\"" + source + "\" has element \"" + element
                    + "\" naming texture " + index + " of " + raw.textures().size()
                    + "; its UVs cannot be normalised without one");
        }
        return raw.textures().get(index);
    }

    // ===============================================================
    // Scratch collections
    // ===============================================================

    /**
     * A vertex's full identity, for sharing.
     *
     * <p>A record so equality and hashing come from the fields rather than being
     * written by hand, which is where a dedup key usually goes wrong: a forgotten
     * field silently merges vertices that differ in it.
     */
    private record VertexKey(
            float px, float py, float pz,
            float nx, float ny, float nz,
            float u, float v,
            int b0, int b1, int b2, int b3,
            float w0, float w1, float w2, float w3,
            int textureIndex) {
    }

    private static final class FloatList {
        private float[] array = new float[1 << 12];
        private int size;

        FloatList add(float value) {
            if (size == array.length) {
                array = Arrays.copyOf(array, array.length * 2);
            }
            array[size++] = value;
            return this;
        }

        int size() {
            return size;
        }

        float[] toArray() {
            return Arrays.copyOf(array, size);
        }
    }

    private static final class IntList {
        private int[] array = new int[1 << 12];
        private int size;

        IntList add(int value) {
            if (size == array.length) {
                array = Arrays.copyOf(array, array.length * 2);
            }
            array[size++] = value;
            return this;
        }

        int size() {
            return size;
        }

        int[] toArray() {
            return Arrays.copyOf(array, size);
        }
    }
}
