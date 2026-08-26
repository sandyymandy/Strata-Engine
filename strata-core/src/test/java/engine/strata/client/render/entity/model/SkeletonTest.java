package engine.strata.client.render.entity.model;

import engine.strata.client.render.entity.format.EntityModelFormatException;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawArmature;
import engine.strata.client.render.entity.format.RawModel.RawBone;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// SkeletonTest
// ===============================================================

/**
 * The flattened skeleton and its pose walk, which are matrix arithmetic and
 * nothing else.
 *
 * <p>Built from {@link RawModel} records directly rather than from bytes: what
 * is under test is how two hierarchies become one tree and how that tree poses,
 * and routing it through the reader would only mean a parsing bug could fail
 * these tests too.
 *
 * <p>The bind-matrix assertions are the ones worth reading. A group bone and an
 * armature bone need <em>opposite</em> treatment at rest, and getting either
 * backwards produces a model that is intact but posed wrongly &mdash; which
 * reads as a bad export rather than a bad bind, and is therefore looked for in
 * the wrong place first.
 */
final class SkeletonTest {

    private static final float TOLERANCE = 0.0001f;

    // ===============================================================
    // Building
    // ===============================================================

    @Test
    void convertsPivotsFromModelUnitsToBlocks() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("root", -1, 32, 64, -96, 0, 0, 0)),
                List.of());

        /* 32 authored units is one block, so these are 1, 2 and -3. */
        assertEquals(1.0f, skeleton.bone(0).pivot().getX(), TOLERANCE);
        assertEquals(2.0f, skeleton.bone(0).pivot().getY(), TOLERANCE);
        assertEquals(-3.0f, skeleton.bone(0).pivot().getZ(), TOLERANCE);
    }

    @Test
    void keepsGroupBoneIndicesSoRawReferencesStillResolve() {
        Skeleton skeleton = skeletonOf(
                List.of(
                        groupBone("root", -1, 0, 0, 0, 0, 0, 0),
                        groupBone("torso", 0, 0, 32, 0, 0, 0, 0),
                        groupBone("head", 1, 0, 64, 0, 0, 0, 0)),
                List.of());

        assertEquals(3, skeleton.size());
        assertEquals("root", skeleton.bone(0).name());
        assertEquals("torso", skeleton.bone(1).name());
        assertEquals("head", skeleton.bone(2).name());
        assertEquals(1, skeleton.bone(2).parentIndex());
    }

    @Test
    void appendsArmatureBonesAfterGroupBonesAndRebasesTheirParents() {
        Skeleton skeleton = skeletonOf(
                List.of(
                        groupBone("root", -1, 0, 0, 0, 0, 0, 0),
                        groupBone("head", 0, 0, 64, 0, 0, 0, 0)),
                List.of(new RawArmature("hair", vec(0, 64, 0), 1, false, List.of(
                        bone("hair_root", -1, 0, 64, 0, 0, 0, 0, 8, false),
                        bone("hair_tip", 0, 0, 96, 0, 0, 0, 0, 8, false)))));

        assertEquals(4, skeleton.size());
        assertEquals(BoneNode.Kind.GROUP, skeleton.bone(1).kind());
        assertEquals(BoneNode.Kind.ARMATURE, skeleton.bone(2).kind());

        /* The armature's own root inherits the group bone the armature hangs from. */
        assertEquals(1, skeleton.bone(2).parentIndex(),
                "an armature root follows the group bone it is parented to");

        /* A bone parented inside the armature is rebased onto the appended block. */
        assertEquals(2, skeleton.bone(3).parentIndex());
    }

    @Test
    void anArmatureWithNoParentBoneStaysARoot() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("root", -1, 0, 0, 0, 0, 0, 0)),
                List.of(new RawArmature("loose", vec(0, 0, 0), -1, false, List.of(
                        bone("loose_root", -1, 0, 0, 0, 0, 0, 0, 8, false)))));

        assertTrue(skeleton.bone(1).isRoot());
    }

    @Test
    void carriesThePhysicsFlagThroughFromTheModel() {
        /*
         * The armature is what says this, so every bone in it inherits the answer: a
         * chain with half its bones keyed and half simulated has no coherent pose.
         */
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("root", -1, 0, 0, 0, 0, 0, 0)),
                List.of(new RawArmature("hair", vec(0, 0, 0), -1, true, List.of(
                        bone("hair", -1, 0, 32, 0, 0, 0, 0, 16, false)))));

        assertTrue(skeleton.bone(1).physicsSimulated(),
                "the model declares which armatures simulate; the engine does not guess");
        assertFalse(skeleton.bone(0).physicsSimulated(), "a group bone is never simulated");
        assertEquals(0.5f, skeleton.bone(1).length(), TOLERANCE, "length is in blocks too");
    }

    @Test
    void resolvesBonesByName() {
        Skeleton skeleton = skeletonOf(
                List.of(
                        groupBone("root", -1, 0, 0, 0, 0, 0, 0),
                        groupBone("head", 0, 0, 64, 0, 0, 0, 0)),
                List.of());

        assertEquals(1, skeleton.indexOf("head"));
        assertEquals(-1, skeleton.indexOf("nothing_called_this"),
                "an unresolvable name reports rather than guessing");
    }

    // ===============================================================
    // The pose walk
    // ===============================================================

    @Test
    void rotatesGeometryAboutTheBonesOwnPivot() {
        /* Pivot one block up, rotated a quarter turn about Z. */
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("arm", -1, 0, 32, 0, 0, 0, 90)),
                List.of());

        Matrix4f[] rest = skeleton.restWorldMatrices();

        /* The pivot itself is the fixed point of a rotation about it. */
        assertPosition(rest[0], 0, 1, 0, 0, 1, 0);

        /* A point one block along +X of the pivot swings to one block along +Y. */
        assertPosition(rest[0], 1, 1, 0, 0, 2, 0);
    }

    @Test
    void aChildInheritsItsParentsTransform() {
        Skeleton skeleton = skeletonOf(
                List.of(
                        groupBone("shoulder", -1, 0, 32, 0, 0, 0, 90),
                        groupBone("elbow", 0, 32, 32, 0, 0, 0, 0)),
                List.of());

        Matrix4f[] rest = skeleton.restWorldMatrices();

        /*
         * The child adds no rotation of its own, so it contributes nothing and a point
         * at its pivot lands exactly where the parent's rotation puts it.
         */
        assertPosition(rest[1], 1, 1, 0, 0, 2, 0);
    }

    @Test
    void poseRotationsAddToTheAuthoredRestRotation() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("arm", -1, 0, 32, 0, 0, 0, 30)),
                List.of());

        float[] channels = new float[Skeleton.CHANNELS_PER_BONE];
        channels[Skeleton.ROTATION + 2] = (float) Math.toRadians(60.0);

        Matrix4f[] posed = skeleton.allocate();
        skeleton.pose(channels, posed);

        /*
         * Thirty authored plus sixty animated is the same quarter turn as ninety
         * authored. A system that replaced the rest rotation would need every clip to
         * restate the whole rig, and any bone a clip forgot would snap to zero.
         */
        assertPosition(posed[0], 1, 1, 0, 0, 2, 0);
    }

    @Test
    void aRestPoseIsWhatPosingWithNothingProduces() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("arm", -1, 0, 32, 0, 0, 0, 12.5f)),
                List.of());

        Matrix4f[] rest = skeleton.restWorldMatrices();
        Matrix4f[] posed = skeleton.allocate();
        skeleton.pose(new float[skeleton.size() * Skeleton.CHANNELS_PER_BONE], posed);

        assertTrue(rest[0].equals(posed[0], TOLERANCE),
                "an all-zero pose is the rest pose");
    }

    @Test
    void poseTranslationMovesABoneAndEverythingUnderIt() {
        Skeleton skeleton = skeletonOf(
                List.of(
                        groupBone("torso", -1, 0, 32, 0, 0, 0, 0),
                        groupBone("head", 0, 0, 64, 0, 0, 0, 0)),
                List.of());

        float[] channels = new float[skeleton.size() * Skeleton.CHANNELS_PER_BONE];
        channels[Skeleton.TRANSLATION + 1] = 0.5f;

        Matrix4f[] posed = skeleton.allocate();
        skeleton.pose(channels, posed);

        /*
         * Half a block up on the torso lifts the head with it, because translation
         * lands in the world matrix the children inherit. A translation applied after
         * the walk instead would move a torso out from under its own skull.
         */
        assertPosition(posed[0], 0, 1, 0, 0, 1.5f, 0);
        assertPosition(posed[1], 0, 2, 0, 0, 2.5f, 0);
    }

    @Test
    void poseScaleGrowsGeometryAboutThePivotAndZeroLeavesItAlone() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("arm", -1, 0, 32, 0, 0, 0, 0)),
                List.of());

        float[] channels = new float[skeleton.size() * Skeleton.CHANNELS_PER_BONE];
        Matrix4f[] posed = skeleton.allocate();

        /*
         * Scale is stored as a delta from one, so an untouched buffer of zeroes has to
         * mean "unchanged" rather than "collapse this bone to a point" — which is what
         * a buffer holding the factor directly would mean, and it would do it to every
         * bone no clip mentioned.
         */
        skeleton.pose(channels, posed);
        assertPosition(posed[0], 0, 2, 0, 0, 2, 0);

        channels[Skeleton.SCALE] = 1.0f;
        channels[Skeleton.SCALE + 1] = 1.0f;
        channels[Skeleton.SCALE + 2] = 1.0f;
        skeleton.pose(channels, posed);

        /* Doubling about a pivot one block up sends a point one block above it to two. */
        assertPosition(posed[0], 0, 2, 0, 0, 3, 0);
        assertPosition(posed[0], 0, 1, 0, 0, 1, 0);
    }

    @Test
    void eulerAnglesApplyZThenYThenXWhenTwoAxesTurnAtOnce() {
        /*
         * The order every published model has so far failed to distinguish: each bone in
         * the player rig turns on one axis, where all six orders agree. Two axes at once
         * is what separates them, and this is the assertion that pins which one the walk
         * commits to. Blockbench's ModelFormat.euler_order defaults to 'ZYX' and the
         * entity format does not override it, so ZYX is the answer that matches the
         * viewport a clip was authored in.
         */
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("joint", -1, 0, 0, 0, 0, 0, 0)),
                List.of());

        float rx = (float) Math.toRadians(30.0);
        float ry = (float) Math.toRadians(40.0);
        float rz = (float) Math.toRadians(50.0);

        float[] channels = new float[Skeleton.CHANNELS_PER_BONE];
        channels[Skeleton.ROTATION] = rx;
        channels[Skeleton.ROTATION + 1] = ry;
        channels[Skeleton.ROTATION + 2] = rz;

        Matrix4f[] posed = skeleton.allocate();
        skeleton.pose(channels, posed);

        Matrix4f zyx = new Matrix4f().rotateZ(rz).rotateY(ry).rotateX(rx);
        Matrix4f xyz = new Matrix4f().rotateX(rx).rotateY(ry).rotateZ(rz);

        assertFalse(zyx.equals(xyz, TOLERANCE),
                "these angles must actually tell the two orders apart, or this proves nothing");
        assertTrue(posed[0].equals(zyx, TOLERANCE),
                "the pose walk composes Rz then Ry then Rx");
    }

    // ===============================================================
    // Binding — where the two kinds differ
    // ===============================================================

    @Test
    void aGroupBoneBindsToIdentitySoItsRestRotationStillShows() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("arm", -1, 0, 32, 0, 0, 0, 90)),
                List.of());

        Matrix4f inverseBind = skeleton.inverseBindMatrices()[0];
        assertTrue(inverseBind.equals(new Matrix4f(), TOLERANCE),
                "a group bone owns geometry authored in absolute model space");

        /*
         * The consequence, and the whole point: at rest, a group bone's skinning
         * matrix still carries its authored rotation, so the model displays posed the
         * way Blockbench shows it rather than with every rest rotation cancelled out.
         */
        Matrix4f skinning = new Matrix4f(skeleton.restWorldMatrices()[0]).mul(inverseBind);
        assertPosition(skinning, 1, 1, 0, 0, 2, 0);
    }

    @Test
    void anArmatureBoneBindsToItsRestPoseSoAVertexStartsWhereItWasAuthored() {
        Skeleton skeleton = skeletonOf(
                List.of(),
                List.of(new RawArmature("hair", vec(0, 32, 0), -1, false, List.of(
                        bone("hair_root", -1, 0, 32, 0, 0, 0, 90, 8, false)))));

        Matrix4f rest = skeleton.restWorldMatrices()[0];
        Matrix4f inverseBind = skeleton.inverseBindMatrices()[0];

        /*
         * The opposite of the group case: a weighted vertex is authored in its bind
         * pose, so at rest the two must cancel and leave it exactly where it was.
         */
        Matrix4f skinning = new Matrix4f(rest).mul(inverseBind);
        assertTrue(skinning.equals(new Matrix4f(), TOLERANCE),
                "rest world times inverse bind is the identity for a weighted bone");
        assertPosition(skinning, 1, 1, 0, 1, 1, 0);
    }

    @Test
    void anArmatureBoneRotatesAboutItsHeadInTheWorldNotItsOffset() {
        /*
         * A chain as Blockbench writes one: the root's head is a model-space point and
         * every child's head is an offset from its parent, equal to the parent's length.
         * Here that puts bone two at (0,15,0) in blocks, reached as 320 + 160 authored
         * units.
         */
        Skeleton skeleton = skeletonOf(
                List.of(),
                List.of(new RawArmature("tail", vec(0, 0, 0), -1, false, List.of(
                        bone("tail_root", -1, 0, 320, 0, 0, 0, 0, 160, false),
                        bone("tail_tip", 0, 0, 160, 0, 0, 0, 0, 160, false)))));

        float[] channels = new float[skeleton.size() * Skeleton.CHANNELS_PER_BONE];
        channels[Skeleton.CHANNELS_PER_BONE + Skeleton.ROTATION + 2] =
                (float) Math.toRadians(90.0);

        Matrix4f[] posed = skeleton.allocate();
        skeleton.pose(channels, posed);
        Matrix4f skinning = new Matrix4f(posed[1]).mul(skeleton.inverseBindMatrices()[1]);

        /*
         * A vertex five blocks above the tip bone's head swings to five blocks beside it.
         * Treating the head as a model-space pivot instead rotates about (0,5,0) and puts
         * the vertex at (-15,5,0): intact, plausible, and nowhere near right — which is
         * what a mesh weighted across such a chain looked like.
         */
        assertPosition(skinning, 0, 20, 0, -5, 15, 0);
    }

    @Test
    void anArmatureChainIsStillTheIdentityAtRest() {
        /*
         * The reason the offset bug survived: at rest every skinning matrix is the
         * identity whichever way the head is read, so only an animated bone tells them
         * apart.
         */
        Skeleton skeleton = skeletonOf(
                List.of(),
                List.of(new RawArmature("tail", vec(0, 0, 0), -1, false, List.of(
                        bone("tail_root", -1, 0, 320, 0, 0, 0, 0, 160, false),
                        bone("tail_tip", 0, 0, 160, 0, 0, 0, 0, 160, false)))));

        Matrix4f[] rest = skeleton.restWorldMatrices();
        Matrix4f[] inverseBind = skeleton.inverseBindMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(new Matrix4f(rest[bone]).mul(inverseBind[bone])
                            .equals(new Matrix4f(), TOLERANCE),
                    "bone " + bone + " moves a vertex at rest");
        }
    }

    @Test
    void resolvesArmatureLocalWeightsToPaletteIndices() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("root", -1, 0, 0, 0, 0, 0, 0)),
                List.of(
                        new RawArmature("a", vec(0, 0, 0), -1, false, List.of(
                                bone("a0", -1, 0, 0, 0, 0, 0, 0, 8, false),
                                bone("a1", 0, 0, 0, 0, 0, 0, 0, 8, false))),
                        new RawArmature("b", vec(0, 0, 0), -1, false, List.of(
                                bone("b0", -1, 0, 0, 0, 0, 0, 0, 8, false)))));

        /* Armature 0's bones follow the single group bone; armature 1's follow those. */
        assertEquals(1, skeleton.armatureBone(0, 0));
        assertEquals(2, skeleton.armatureBone(0, 1));
        assertEquals(3, skeleton.armatureBone(1, 0));
    }

    @Test
    void refusesAWeightNamingABoneItsArmatureDoesNotHave() {
        Skeleton skeleton = skeletonOf(
                List.of(),
                List.of(new RawArmature("a", vec(0, 0, 0), -1, false, List.of(
                        bone("a0", -1, 0, 0, 0, 0, 0, 0, 8, false)))));

        /* Reading past this armature would silently borrow the next one's bone. */
        assertThrows(EntityModelFormatException.class, () -> skeleton.armatureBone(0, 1));
        assertThrows(EntityModelFormatException.class, () -> skeleton.armatureBone(1, 0));
    }

    // ===============================================================
    // What it refuses
    // ===============================================================

    @Test
    void refusesABoneParentedToOneThatComesAfterIt() {
        /*
         * Posing is a single forward walk that reads the parent's finished matrix. Out
         * of order it would not crash — it would pose against last frame's matrix,
         * which is wrong in a way that gets blamed on the animation for a week.
         */
        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> skeletonOf(
                        List.of(
                                groupBone("child", 1, 0, 0, 0, 0, 0, 0),
                                groupBone("parent", -1, 0, 0, 0, 0, 0, 0)),
                        List.of()));
        assertTrue(thrown.getMessage().contains("parents first"), thrown.getMessage());
    }

    @Test
    void refusesAnArmatureParentedToABoneThatDoesNotExist() {
        assertThrows(EntityModelFormatException.class, () -> skeletonOf(
                List.of(groupBone("root", -1, 0, 0, 0, 0, 0, 0)),
                List.of(new RawArmature("hair", vec(0, 0, 0), 7, false, List.of(
                        bone("hair_root", -1, 0, 0, 0, 0, 0, 0, 8, false))))));
    }

    @Test
    void refusesAPoseBufferTooSmallForTheSkeleton() {
        Skeleton skeleton = skeletonOf(
                List.of(
                        groupBone("a", -1, 0, 0, 0, 0, 0, 0),
                        groupBone("b", 0, 0, 0, 0, 0, 0, 0)),
                List.of());

        assertThrows(IllegalArgumentException.class,
                () -> skeleton.pose(null, new Matrix4f[] {new Matrix4f()}));
        assertThrows(IllegalArgumentException.class,
                () -> skeleton.pose(new float[3], skeleton.allocate()));
    }

    @Test
    void aBonesOwnRotationLeavesItsPivotWhereItIs() {
        /*
         * The invariant the first-person camera stands on. A bone transform is
         * T(p) . R . T(-p), so its translation column is p - R.p — a number that grows
         * with the rotation and says nothing about where the bone went. Reading that
         * column to place the camera threw it a block behind the player the moment
         * anybody looked down, because Pose.look turns the head by their own pitch.
         */
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("head", -1, 0, 48, 0, 0, 0, 0)),
                List.of());

        float[] channels = new float[skeleton.size() * Skeleton.CHANNELS_PER_BONE];
        channels[Skeleton.ROTATION] = (float) Math.toRadians(45.0);

        Matrix4f[] posed = skeleton.allocate();
        skeleton.pose(channels, posed);

        Vec3f pivot = skeleton.bone(0).pivot();
        assertPosition(posed[0], pivot.getX(), pivot.getY(), pivot.getZ(),
                pivot.getX(), pivot.getY(), pivot.getZ());

        assertTrue(Math.abs(posed[0].m31()) > 0.1f,
                "while the translation column has moved a long way, which is the trap");
    }

    // ===============================================================
    // Subtrees — what first person takes off
    // ===============================================================

    @Test
    void aSubtreeIncludesItsRootAndEveryDescendant() {
        /* torso -> neck -> head -> face, which is the shape a rig hangs a face on. */
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("torso", -1, 0, 0, 0, 0, 0, 0),
                        groupBone("neck", 0, 0, 0, 0, 0, 0, 0),
                        groupBone("head", 1, 0, 0, 0, 0, 0, 0),
                        groupBone("face", 2, 0, 0, 0, 0, 0, 0)),
                List.of());

        int neck = skeleton.indexOf("neck");
        assertTrue(skeleton.isDescendantOf(neck, neck), "a bone is in its own subtree");
        assertTrue(skeleton.isDescendantOf(skeleton.indexOf("head"), neck));
        assertTrue(skeleton.isDescendantOf(skeleton.indexOf("face"), neck),
                "hiding the neck has to take the face with it, two levels down");
        assertFalse(skeleton.isDescendantOf(skeleton.indexOf("torso"), neck),
                "the body the camera is attached to stays");
    }

    @Test
    void nothingIsInTheSubtreeOfABoneTheModelDoesNotHave() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("torso", -1, 0, 0, 0, 0, 0, 0)),
                List.of());

        assertFalse(skeleton.isDescendantOf(0, -1),
                "a model with no such bone draws whole rather than not at all");
    }

    @Test
    void anArmatureBoneIsInTheSubtreeOfTheGroupBoneItHangsFrom() {
        Skeleton skeleton = skeletonOf(
                List.of(groupBone("torso", -1, 0, 0, 0, 0, 0, 0),
                        groupBone("head", 0, 0, 0, 0, 0, 0, 0)),
                List.of(new RawArmature("hair", vec(0, 0, 0), 1, false, List.of(
                        bone("hair_root", -1, 0, 32, 0, 0, 0, 0, 8, false)))));

        assertTrue(skeleton.isDescendantOf(skeleton.indexOf("hair_root"),
                        skeleton.indexOf("head")),
                "hair parented to the head is inside the head's subtree");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static Skeleton skeletonOf(
            List<RawGroupBone> groupBones, List<RawArmature> armatures) {
        return Skeleton.from(new RawModel(
                400, "strata:test", null, vec(0, 0, 0), vec(0, 0, 0),
                List.of(), List.of(), groupBones, List.of(), List.of(), armatures),
                "test.strentity");
    }

    private static RawGroupBone groupBone(String name, int parent,
                                          float pivotX, float pivotY, float pivotZ,
                                          float rotX, float rotY, float rotZ) {
        return new RawGroupBone(name, parent,
                vec(pivotX, pivotY, pivotZ), vec(rotX, rotY, rotZ), false, List.of());
    }

    private static RawBone bone(String name, int parent,
                                float headX, float headY, float headZ,
                                float rotX, float rotY, float rotZ,
                                float length, boolean hidden) {
        return new RawBone(name, parent, vec(headX, headY, headZ), vec(rotX, rotY, rotZ),
                length, hidden);
    }

    private static Vec3f vec(float x, float y, float z) {
        return new Vec3f(x, y, z);
    }

    /**
     * Asserts where a matrix carries a point, in blocks.
     *
     * <p>Stated as "this authored position ends up here" rather than by comparing
     * sixteen matrix cells, because that is the question the pose walk actually
     * answers and the form a failure is readable in.
     */
    private static void assertPosition(Matrix4f matrix,
                                       float x, float y, float z,
                                       float expectedX, float expectedY, float expectedZ) {
        Vector3f point = matrix.transformPosition(new Vector3f(x, y, z));
        assertEquals(expectedX, point.x, TOLERANCE, "x of " + point);
        assertEquals(expectedY, point.y, TOLERANCE, "y of " + point);
        assertEquals(expectedZ, point.z, TOLERANCE, "z of " + point);
    }
}
