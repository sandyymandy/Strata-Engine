package engine.strata.client.render.entity.model;

import engine.strata.client.render.entity.format.EntityModelFormatException;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawArmature;
import engine.strata.client.render.entity.format.RawModel.RawBone;
import engine.strata.client.render.entity.format.RawModel.RawCuboid;
import engine.strata.client.render.entity.format.RawModel.RawCuboidFace;
import engine.strata.client.render.entity.format.RawModel.RawElement;
import engine.strata.client.render.entity.format.RawModel.RawFace;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.RawModel.RawInfluence;
import engine.strata.client.render.entity.format.RawModel.RawMesh;
import engine.strata.client.render.entity.format.RawModel.RawTexture;
import engine.strata.common.util.Vec3f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ModelBakerTest
// ===============================================================

/**
 * The bake, which turns the file's shape into the runtime's shape.
 *
 * <p>Normals get most of the attention, because winding is the one part of this
 * that fails invisibly in arithmetic and unmistakably on screen: a face wound
 * backwards still has the right position, the right size and the right texture,
 * and is simply not there when you walk round it. Asserting that every face of a
 * box points away from its centre catches all six at once.
 */
final class ModelBakerTest {

    private static final float TOLERANCE = 0.0001f;

    /** One block, in authored units. */
    private static final float BLOCK = 32.0f;

    // ===============================================================
    // Cuboids
    // ===============================================================

    @Test
    void expandsACuboidIntoTwelveTriangles() {
        EntityModel model = bake(cuboidModel(allSixFaces()));

        assertEquals(12, model.triangleCount(), "six faces, two triangles each");
        assertEquals(24, model.vertexCount(),
                "corners are not shared between faces: each carries its own normal");
        assertEquals(1, model.parts().size());
        assertEquals(36, model.parts().get(0).indexCount());
    }

    @Test
    void omitsFacesTheExporterLeftOut() {
        /* An untextured face is absent from the file, and that is authored intent. */
        EntityModel model = bake(cuboidModel(List.of(
                new RawCuboidFace(0, 0, 0, 16, 16, 0),
                new RawCuboidFace(4, 0, 0, 16, 16, 0))));

        assertEquals(4, model.triangleCount(), "two faces, not six");
    }

    @Test
    void everyCuboidFacePointsAwayFromTheBoxItBounds() {
        EntityModel model = bake(cuboidModel(allSixFaces()));

        /* The box spans one block from the origin, so its centre is at (0.5, 0.5, 0.5). */
        Vector3f centre = new Vector3f(0.5f, 0.5f, 0.5f);

        for (int v = 0; v < model.vertexCount(); v++) {
            Vector3f position = positionOf(model, v);
            Vector3f normal = normalOf(model, v);
            Vector3f outward = new Vector3f(position).sub(centre);

            assertTrue(normal.dot(outward) > 0.0f,
                    "vertex " + v + " at " + position + " has inward normal " + normal);
            assertEquals(1.0f, normal.length(), TOLERANCE, "normals are unit length");
        }
    }

    @Test
    void windsTrianglesSoTheirGeometricNormalMatchesTheirVertexNormal() {
        /*
         * The vertex normals could all be right while the winding is backwards, which
         * back-face culling would then discard. This checks the triangles themselves.
         */
        EntityModel model = bake(cuboidModel(allSixFaces()));

        for (int t = 0; t < model.triangleCount(); t++) {
            Vector3f a = positionOf(model, model.indices()[t * 3]);
            Vector3f b = positionOf(model, model.indices()[t * 3 + 1]);
            Vector3f c = positionOf(model, model.indices()[t * 3 + 2]);

            Vector3f wound = new Vector3f(b).sub(a).cross(new Vector3f(c).sub(a)).normalize();
            Vector3f declared = normalOf(model, model.indices()[t * 3]);

            assertEquals(1.0f, wound.dot(declared), TOLERANCE,
                    "triangle " + t + " is wound " + wound + " against a normal of " + declared);
        }
    }

    @Test
    void convertsAuthoredUnitsToBlocksAndAppliesInflation() {
        EntityModel model = bake(cuboidModel(List.of(new RawCuboidFace(4, 0, 0, 16, 16, 0)),
                BLOCK, 0.0f, 0.0f, 0.0f));

        /* The up face sits at the top of a one-block box, inflated by a whole block. */
        for (int v = 0; v < model.vertexCount(); v++) {
            assertEquals(2.0f, positionOf(model, v).y, TOLERANCE,
                    "one block high, inflated by one block on each side");
        }
    }

    @Test
    void normalisesUvsByTheUvGridRatherThanThePixelSize() {
        /*
         * The two are different numbers whenever a texture is unwrapped at other than
         * its own resolution. Dividing by pixels then scales every coordinate by the
         * ratio between the two, and the model samples the wrong part of its atlas.
         */
        EntityModel model = bake(modelOf(
                List.of(new RawTexture("atlas", 1024, 1024, 512, 512)),
                List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                        List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0)))),
                List.of(),
                List.of(new RawCuboid("box", 0, zero(), zero(),
                        zero(), new Vec3f(BLOCK, BLOCK, BLOCK), 0.0f, false,
                        List.of(new RawCuboidFace(4, 0, 0, 512, 512, 0)))),
                List.of()));

        float maxU = 0.0f;
        for (int v = 0; v < model.vertexCount(); v++) {
            maxU = Math.max(maxU, model.uvs()[v * 2]);
        }
        assertEquals(1.0f, maxU, TOLERANCE,
                "512 of a 512 grid is the whole texture, not half of it");
    }

    @Test
    void normalisesUvsByTheTexturesOwnSize() {
        /* A 64x32 texture with the rect covering its left half and full height. */
        EntityModel model = bake(modelOf(
                List.of(new RawTexture("skin", 64, 32)),
                List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                        List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0)))),
                List.of(),
                List.of(new RawCuboid("box", 0, zero(), zero(),
                        zero(), new Vec3f(BLOCK, BLOCK, BLOCK), 0.0f, false,
                        List.of(new RawCuboidFace(4, 0, 0, 32, 32, 0)))),
                List.of()));

        float maxU = 0.0f;
        float maxV = 0.0f;
        for (int v = 0; v < model.vertexCount(); v++) {
            maxU = Math.max(maxU, model.uvs()[v * 2]);
            maxV = Math.max(maxV, model.uvs()[v * 2 + 1]);
        }
        assertEquals(0.5f, maxU, TOLERANCE, "32 of 64 pixels across");
        assertEquals(1.0f, maxV, TOLERANCE, "32 of 32 pixels down");
    }

    // ===============================================================
    // Meshes
    // ===============================================================

    @Test
    void triangulatesAQuadAsTwoTriangles() {
        EntityModel model = bake(quadMeshModel(false, null));

        assertEquals(2, model.triangleCount());
        assertEquals(4, model.vertexCount(), "a flat quad shares all four corners");
    }

    @Test
    void placesMeshVerticesRelativeToTheirOwnOrigin() {
        EntityModel model = bake(quadMeshModel(false, null));

        /* The fixture's origin is one block up, and its corners span one block. */
        for (int v = 0; v < model.vertexCount(); v++) {
            float y = positionOf(model, v).y;
            assertTrue(y >= 1.0f - TOLERANCE && y <= 2.0f + TOLERANCE,
                    "vertex " + v + " at y=" + y + " ignored the mesh origin");
        }
    }

    @Test
    void flatShadingKeepsEachFacesOwnNormal() {
        /*
         * Two quads meeting at a right angle, one facing +Z and one facing -X. Flat
         * shaded, every corner takes its own face's normal and nothing is averaged —
         * which is what keeps the fold a hard edge.
         */
        EntityModel model = bake(foldedMeshModel(false));

        for (int v = 0; v < model.vertexCount(); v++) {
            Vector3f normal = normalOf(model, v);
            boolean axisAligned = normal.equals(new Vector3f(0, 0, 1), TOLERANCE)
                    || normal.equals(new Vector3f(-1, 0, 0), TOLERANCE);
            assertTrue(axisAligned,
                    "vertex " + v + " has an averaged normal " + normal + " under flat shading");
        }
    }

    @Test
    void smoothShadingAveragesNormalsAcrossASharedEdge() {
        EntityModel model = bake(foldedMeshModel(true));

        /* The two corners on the fold see both faces, so they bisect the right angle. */
        Vector3f bisector = new Vector3f(-1, 0, 1).normalize();
        int averaged = 0;
        for (int v = 0; v < model.vertexCount(); v++) {
            Vector3f normal = normalOf(model, v);
            assertEquals(1.0f, normal.length(), TOLERANCE, "still unit length after averaging");
            if (normal.equals(bisector, TOLERANCE)) {
                averaged++;
            }
        }
        assertTrue(averaged > 0, "no vertex on the fold had its normal averaged");
    }

    @Test
    void aUvSeamIsNeverWeldedShut() {
        /*
         * The folded mesh's two faces give their shared corners different texture
         * coordinates, which is what a seam is. Sharing on position and normal alone
         * would weld them and smear the texture across the join, so both shadings keep
         * all eight corners even though smooth shading agrees about the normals.
         */
        assertEquals(8, bake(foldedMeshModel(false)).vertexCount());
        assertEquals(8, bake(foldedMeshModel(true)).vertexCount());
    }

    // ===============================================================
    // Bone binding
    // ===============================================================

    @Test
    void bindsRigidGeometryToTheBoneThatOwnsIt() {
        EntityModel model = bake(twoBoneCuboidModel());

        ModelPart second = model.parts().get(1);
        assertEquals(1, second.boneIndex(), "the second cuboid hangs off the second bone");
        assertTrue(second.isRigid());

        int vertex = model.indices()[second.indexOffset()];
        assertEquals(1.0f, model.boneWeights()[vertex * 4], TOLERANCE);
        assertEquals(0.0f, model.boneWeights()[vertex * 4 + 1], TOLERANCE);

        /*
         * Unused slots repeat the bound bone rather than naming bone zero, so a shader
         * blending all four unconditionally adds nothing and never reads an index this
         * model does not have.
         */
        for (int i = 0; i < 4; i++) {
            assertEquals(1, model.boneIndices()[vertex * 4 + i], "influence slot " + i);
        }
    }

    @Test
    void resolvesSkinnedWeightsToSkeletonIndices() {
        EntityModel model = bake(skinnedMeshModel());

        ModelPart part = model.parts().get(0);
        assertEquals(-1, part.boneIndex(), "a weighted mesh is owned by no single bone");

        /* One group bone precedes the armature, so its bones are indices 1 and 2. */
        boolean sawSplitVertex = false;
        for (int v = 0; v < model.vertexCount(); v++) {
            float first = model.boneWeights()[v * 4];
            if (first > 0.4f && first < 0.6f) {
                sawSplitVertex = true;
                assertEquals(1, model.boneIndices()[v * 4]);
                assertEquals(2, model.boneIndices()[v * 4 + 1]);
                assertEquals(0.5f, model.boneWeights()[v * 4 + 1], TOLERANCE);
            }
        }
        assertTrue(sawSplitVertex, "the fixture splits one vertex evenly across both bones");
    }

    // ===============================================================
    // Sharing
    // ===============================================================

    @Test
    void sharesVerticesOnlyWhenEverythingAboutThemAgrees() {
        EntityModel model = bake(twoBoneCuboidModel());

        /*
         * The two cuboids are identical in shape and touch along a face, but belong to
         * different bones. Sharing on position alone would weld them and make one bone
         * drag the other's geometry with it.
         */
        for (int v = 0; v < model.vertexCount(); v++) {
            for (int w = v + 1; w < model.vertexCount(); w++) {
                if (positionOf(model, v).equals(positionOf(model, w), TOLERANCE)
                        && normalOf(model, v).equals(normalOf(model, w), TOLERANCE)) {
                    assertNotEquals(model.boneIndices()[v * 4], model.boneIndices()[w * 4],
                            "vertices " + v + " and " + w + " agree on everything and "
                                    + "should have been shared");
                }
            }
        }
    }

    // ===============================================================
    // Bounds
    // ===============================================================

    @Test
    void measuresBoundsWhereTheGeometryActuallySitsAtRest() {
        /*
         * The exporter's header box is computed with no bone transform applied, so a
         * bone with a rest rotation puts geometry outside it. Culling against a box
         * that is too small does not draw a smaller model — it stops drawing the whole
         * model early, so limbs pop out at the edge of the screen.
         */
        EntityModel model = bake(modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("shoulder", -1,
                        new Vec3f(0, BLOCK, 0), new Vec3f(0, 0, 90), false,
                        List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0)))),
                List.of(),
                List.of(box(new Vec3f(0, 0, 0), new Vec3f(BLOCK, BLOCK, BLOCK))),
                List.of()));

        /*
         * A one-block box authored at x,y in [0,1], pivoted at y=1 and rotated a
         * quarter turn about Z, swings up and across into y in [1,2]. The header's box
         * would still say y in [0,1] — describing where the geometry was authored
         * rather than where it is.
         */
        assertEquals(1.0f, model.boundsMin().getY(), TOLERANCE);
        assertEquals(2.0f, model.boundsMax().getY(), TOLERANCE);
        assertEquals(0.0f, model.boundsMin().getX(), TOLERANCE);
        assertEquals(1.0f, model.boundsMax().getX(), TOLERANCE);
    }

    // ===============================================================
    // What it refuses
    // ===============================================================

    @Test
    void refusesAnElementNamingATextureTheModelDoesNotHave() {
        /* A substituted texture does not look missing — it scales every UV silently. */
        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> bake(modelOf(
                        List.of(),
                        List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                                List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0)))),
                        List.of(),
                        List.of(new RawCuboid("box", 0, zero(), zero(), zero(),
                                new Vec3f(BLOCK, BLOCK, BLOCK), 0.0f, false,
                                List.of(new RawCuboidFace(4, 0, 0, 16, 16, 0)))),
                        List.of())));
        assertTrue(thrown.getMessage().contains("normalised"), thrown.getMessage());
    }

    @Test
    void refusesABoneNamingGeometryThatIsNotThere() {
        assertThrows(EntityModelFormatException.class, () -> bake(modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                        List.of(new RawElement(RawModel.ELEMENT_CUBOID, 3)))),
                List.of(), List.of(), List.of())));
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static EntityModel bake(RawModel raw) {
        return ModelBaker.bake(raw, "test.strentity");
    }

    private static List<RawCuboidFace> allSixFaces() {
        return List.of(
                new RawCuboidFace(0, 0, 0, 16, 16, 0),
                new RawCuboidFace(1, 0, 0, 16, 16, 0),
                new RawCuboidFace(2, 0, 0, 16, 16, 0),
                new RawCuboidFace(3, 0, 0, 16, 16, 0),
                new RawCuboidFace(4, 0, 0, 16, 16, 0),
                new RawCuboidFace(5, 0, 0, 16, 16, 0));
    }

    private static RawModel cuboidModel(List<RawCuboidFace> faces) {
        return cuboidModel(faces, 0.0f, 0.0f, 0.0f, 0.0f);
    }

    private static RawModel cuboidModel(List<RawCuboidFace> faces, float inflate,
                                        float rotX, float rotY, float rotZ) {
        return modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                        List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0)))),
                List.of(),
                List.of(new RawCuboid("box", 0, zero(), new Vec3f(rotX, rotY, rotZ),
                        zero(), new Vec3f(BLOCK, BLOCK, BLOCK), inflate, false, faces)),
                List.of());
    }

    private static RawModel twoBoneCuboidModel() {
        return modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(
                        new RawGroupBone("lower", -1, zero(), zero(), false,
                                List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0))),
                        new RawGroupBone("upper", 0, zero(), zero(), false,
                                List.of(new RawElement(RawModel.ELEMENT_CUBOID, 1)))),
                List.of(),
                List.of(
                        box(zero(), new Vec3f(BLOCK, BLOCK, BLOCK)),
                        box(new Vec3f(0, BLOCK, 0), new Vec3f(BLOCK, BLOCK * 2, BLOCK))),
                List.of());
    }

    private static RawCuboid box(Vec3f from, Vec3f to) {
        return new RawCuboid("box", 0, zero(), zero(), from, to, 0.0f, false, allSixFaces());
    }

    /** A single quad, one block square, sitting one block above the origin. */
    private static RawModel quadMeshModel(boolean smooth, List<List<RawInfluence>> skin) {
        return modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                        List.of(new RawElement(RawModel.ELEMENT_MESH, 0)))),
                List.of(new RawMesh("quad", 0, new Vec3f(0, BLOCK, 0), zero(),
                        false, smooth, -1,
                        new float[] {0, 0, 0, BLOCK, 0, 0, BLOCK, BLOCK, 0, 0, BLOCK, 0},
                        List.of(new RawFace(new int[] {0, 1, 2, 3},
                                new float[] {0, 0, 16, 0, 16, 16, 0, 16})),
                        skin == null ? List.of() : skin)),
                List.of(),
                List.of());
    }

    /** Two quads meeting at a right angle, sharing one edge. */
    private static RawModel foldedMeshModel(boolean smooth) {
        return modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("root", -1, zero(), zero(), false,
                        List.of(new RawElement(RawModel.ELEMENT_MESH, 0)))),
                List.of(new RawMesh("fold", 0, zero(), zero(), false, smooth, -1,
                        new float[] {
                                0, 0, 0,
                                BLOCK, 0, 0,
                                BLOCK, BLOCK, 0,
                                0, BLOCK, 0,
                                BLOCK, 0, BLOCK,
                                BLOCK, BLOCK, BLOCK},
                        List.of(
                                new RawFace(new int[] {0, 1, 2, 3},
                                        new float[] {0, 0, 16, 0, 16, 16, 0, 16}),
                                new RawFace(new int[] {1, 4, 5, 2},
                                        new float[] {0, 0, 16, 0, 16, 16, 0, 16})),
                        List.of())),
                List.of(),
                List.of());
    }

    /** The same quad with one corner the weight brush never reached. */
    private static RawModel meshWithAnUnweightedVertex() {
        return modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("head", -1, zero(), zero(), false, List.of())),
                List.of(new RawMesh("hair", 0, zero(), zero(), false, false, 0,
                        new float[] {0, 0, 0, BLOCK, 0, 0, BLOCK, BLOCK, 0, 0, BLOCK, 0},
                        List.of(new RawFace(new int[] {0, 1, 2, 3},
                                new float[] {0, 0, 16, 0, 16, 16, 0, 16})),
                        List.of(
                                List.of(new RawInfluence(0, 1.0f)),
                                List.of(new RawInfluence(0, 1.0f)),
                                List.of(new RawInfluence(1, 1.0f)),
                                List.of()))),
                List.of(),
                List.of(new RawArmature("rig", zero(), 0, false, List.of(
                        new RawBone("root", -1, zero(), zero(), 8, false),
                        new RawBone("tip", 0, new Vec3f(0, BLOCK, 0), zero(),
                                8, false)))));
    }

    /** A quad weighted across a two-bone armature, one vertex split evenly. */
    private static RawModel skinnedMeshModel() {
        return modelOf(
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("head", -1, zero(), zero(), false, List.of())),
                List.of(new RawMesh("hair", 0, zero(), zero(), false, false, 0,
                        new float[] {0, 0, 0, BLOCK, 0, 0, BLOCK, BLOCK, 0, 0, BLOCK, 0},
                        List.of(new RawFace(new int[] {0, 1, 2, 3},
                                new float[] {0, 0, 16, 0, 16, 16, 0, 16})),
                        List.of(
                                List.of(new RawInfluence(0, 1.0f)),
                                List.of(new RawInfluence(0, 1.0f)),
                                List.of(new RawInfluence(0, 0.5f), new RawInfluence(1, 0.5f)),
                                List.of(new RawInfluence(1, 1.0f))))),
                List.of(),
                List.of(new RawArmature("rig", zero(), 0, false, List.of(
                        new RawBone("root", -1, zero(), zero(), 8, false),
                        new RawBone("tip", 0, new Vec3f(0, BLOCK, 0), zero(),
                                8, false)))));
    }

    // ===============================================================
    // A vertex nobody painted
    // ===============================================================

    @Test
    void aVertexWeightedToNoBoneDoesNotCostTheWholeModel() {
        /*
         * Blockbench draws an unpainted vertex where it was authored and simply does not
         * deform it. Refusing the model over one was the engine inventing a rule the
         * editor does not have, and an author who left a fold of cloth unpainted lost the
         * entire entity to it.
         */
        EntityModel model = bake(meshWithAnUnweightedVertex());

        assertEquals(1, model.parts().size(), "the model still bakes");
        assertTrue(model.vertexCount() >= 4, "and keeps its geometry");
    }

    @Test
    void anUnweightedVertexHangsOffTheBoneTheArmatureDoes() {
        /*
         * Not the armature's own root: posing that moves everything weighted to it, and a
         * vertex nobody weighted should stay where it was. The rigid frame above the
         * armature is what gives that, and it is also what stops the vertex collapsing to
         * the model origin, which is what a zero weight sum does on the GPU.
         */
        EntityModel model = bake(meshWithAnUnweightedVertex());
        Skeleton skeleton = model.skeleton();

        /*
         * Nothing in the fixture weights anything to the head, which is what the armature
         * hangs off - so a vertex bound to it is the unpainted one, and finding it there
         * is the whole assertion.
         */
        boolean anchored = false;
        for (int v = 0; v < model.vertexCount(); v++) {
            float total = 0.0f;
            for (int i = 0; i < EntityModel.INFLUENCES_PER_VERTEX; i++) {
                total += model.boneWeights()[v * EntityModel.INFLUENCES_PER_VERTEX + i];
            }
            assertEquals(1.0f, total, TOLERANCE,
                    "vertex " + v + " does not sum to one, so it would move to the origin");

            int bone = model.boneIndices()[v * EntityModel.INFLUENCES_PER_VERTEX];
            if (model.boneWeights()[v * EntityModel.INFLUENCES_PER_VERTEX] == 1.0f
                    && "head".equals(skeleton.bone(bone).name())) {
                anchored = true;
            }
        }

        assertTrue(anchored,
                "the unpainted vertex is not bound to the bone the armature hangs off");
    }

    private static RawModel modelOf(List<RawTexture> textures,
                                    List<RawGroupBone> bones,
                                    List<RawMesh> meshes,
                                    List<RawCuboid> cuboids,
                                    List<RawArmature> armatures) {
        return new RawModel(400, "strata:test", null, zero(), zero(),
                List.of(), textures, bones, meshes, cuboids, armatures);
    }

    private static Vec3f zero() {
        return new Vec3f(0, 0, 0);
    }

    private static Vector3f positionOf(EntityModel model, int vertex) {
        return new Vector3f(
                model.positions()[vertex * 3],
                model.positions()[vertex * 3 + 1],
                model.positions()[vertex * 3 + 2]);
    }

    private static Vector3f normalOf(EntityModel model, int vertex) {
        return new Vector3f(
                model.normals()[vertex * 3],
                model.normals()[vertex * 3 + 1],
                model.normals()[vertex * 3 + 2]);
    }
}
