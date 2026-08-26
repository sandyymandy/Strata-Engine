package engine.strata.client.render.entity.pose;

import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// PoseTest
// ===============================================================

/**
 * Posing a skeleton, which is the same tree walk the bake uses with offsets
 * added.
 *
 * <p>The interesting cases are all about what a pose leaves alone. Head tracking
 * writes one bone of thirty-six, and a pose that disturbed the other
 * thirty-five &mdash; or that failed to carry the head's children with it
 * &mdash; is a character whose face detaches from their skull, which is obvious
 * on screen and invisible in a stack trace.
 */
final class PoseTest {

    private static final float TOLERANCE = 0.0001f;

    /** One block, in authored model units. */
    private static final float BLOCK = 32.0f;

    // ===============================================================
    // What a pose leaves alone
    // ===============================================================

    @Test
    void anUntouchedPoseIsTheRestPose() {
        Skeleton skeleton = rig();
        Pose pose = new Pose(skeleton);
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE),
                    "bone " + bone + " moved without being asked to");
        }
    }

    @Test
    void turningTheHeadLeavesEveryOtherBoneWhereItWas() {
        Skeleton skeleton = rig();
        Matrix4f[] rest = skeleton.restWorldMatrices();

        Pose pose = new Pose(skeleton);
        pose.look(skeleton.indexOf(Pose.HEAD_BONE), 40.0f, 0.0f);
        pose.update();

        for (String untouched : new String[] {"root", "torso", "armR"}) {
            int bone = skeleton.indexOf(untouched);
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE),
                    untouched + " moved when only the head was asked to");
        }
    }

    @Test
    void resetReturnsTheSkeletonToRest() {
        Skeleton skeleton = rig();
        Pose pose = new Pose(skeleton);

        pose.look(skeleton.indexOf(Pose.HEAD_BONE), 60.0f, 30.0f);
        pose.update();
        pose.reset();
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE),
                    "bone " + bone + " kept last frame's rotation");
        }
    }

    // ===============================================================
    // What it does move
    // ===============================================================

    @Test
    void theHeadTurnsTheWayTheEntityIsLooking() {
        Skeleton skeleton = rig();
        Pose pose = new Pose(skeleton);

        /* A quarter turn of lead, so a point in front of the head swings to one side. */
        pose.look(skeleton.indexOf(Pose.HEAD_BONE), 90.0f, 0.0f);
        pose.update();

        /*
         * The head's pivot is two blocks up and the model faces -Z, so a point a block
         * in front of the pivot should end up a block to one side of it.
         */
        Vector3f ahead = pose.matrix(skeleton.indexOf(Pose.HEAD_BONE))
                .transformPosition(new Vector3f(0.0f, 2.0f, -1.0f));

        assertEquals(2.0f, ahead.y, TOLERANCE, "a yaw turn does not raise or lower the head");
        assertEquals(0.0f, ahead.z, TOLERANCE, "it is no longer in front");
        assertEquals(1.0f, Math.abs(ahead.x), TOLERANCE, "it is beside instead");
    }

    @Test
    void pitchTipsTheHeadWithoutTurningIt() {
        Skeleton skeleton = rig();
        Pose pose = new Pose(skeleton);

        pose.look(skeleton.indexOf(Pose.HEAD_BONE), 0.0f, Pose.MAX_LOOK_DOWN);
        pose.update();

        Vector3f ahead = pose.matrix(skeleton.indexOf(Pose.HEAD_BONE))
                .transformPosition(new Vector3f(0.0f, 2.0f, -1.0f));

        assertEquals(0.0f, ahead.x, TOLERANCE, "pitch does not turn a head sideways");
        assertTrue(ahead.y < 2.0f, "positive pitch is looking down, so the head tips down");
    }

    // ===============================================================
    // How far a neck bends
    // ===============================================================

    @Test
    void aHeadNeverTipsFurtherThanANeckBendsEvenWhenTheAimDoes() {
        /*
         * A player may aim nearly straight up, and must - it is what they are pointing
         * at. A neck drawn to match would put a chin through the back of its own skull,
         * so the depiction stops well short of the aim. The two are different questions
         * and only one of them is clamped here.
         */
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose extreme = new Pose(skeleton);
        extreme.look(head, 0.0f, -89.0f);
        extreme.update();

        Pose clamped = new Pose(skeleton);
        clamped.look(head, 0.0f, -Pose.MAX_LOOK_UP);
        clamped.update();

        assertTrue(extreme.matrix(head).equals(clamped.matrix(head), TOLERANCE),
                "aiming past the limit draws the same head as aiming at it");
    }

    @Test
    void lookingDownIsClampedSeparatelyFromLookingUp() {
        /* A chin reaches the chest sooner than a skull reaches the spine. */
        assertTrue(Pose.MAX_LOOK_DOWN < Pose.MAX_LOOK_UP,
                "the two limits are different numbers on purpose");

        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose extreme = new Pose(skeleton);
        extreme.look(head, 0.0f, 89.0f);
        extreme.update();

        Pose clamped = new Pose(skeleton);
        clamped.look(head, 0.0f, Pose.MAX_LOOK_DOWN);
        clamped.update();

        assertTrue(extreme.matrix(head).equals(clamped.matrix(head), TOLERANCE));
    }

    @Test
    void aimingInsideTheLimitIsDrawnExactly() {
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose looked = new Pose(skeleton);
        looked.look(head, 0.0f, 20.0f);
        looked.update();

        Pose rotated = new Pose(skeleton);
        rotated.rotate(head, -20.0f, 0.0f, 0.0f);
        rotated.update();

        assertTrue(looked.matrix(head).equals(rotated.matrix(head), TOLERANCE),
                "a pitch within the limit passes through untouched");
    }

    @Test
    void aBoneParentedToTheHeadComesWithIt() {
        /*
         * The eyes and mouth hang off the head, so a head that turned without them
         * would leave a face floating where the character used to be looking.
         */
        Skeleton skeleton = rig();
        Matrix4f[] rest = skeleton.restWorldMatrices();

        Pose pose = new Pose(skeleton);
        pose.look(skeleton.indexOf(Pose.HEAD_BONE), 45.0f, 0.0f);
        pose.update();

        int face = skeleton.indexOf("face");
        assertTrue(!pose.matrix(face).equals(rest[face], TOLERANCE),
                "the face did not follow the head");
    }

    @Test
    void rotationsFromTwoContributorsAddRatherThanReplace() {
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose combined = new Pose(skeleton);
        combined.rotate(head, 0.0f, 30.0f, 0.0f);
        combined.rotate(head, 0.0f, 60.0f, 0.0f);
        combined.update();

        Pose single = new Pose(skeleton);
        single.rotate(head, 0.0f, 90.0f, 0.0f);
        single.update();

        assertTrue(combined.matrix(head).equals(single.matrix(head), TOLERANCE),
                "thirty and sixty should compose into ninety");
    }

    // ===============================================================
    // The other two channels
    // ===============================================================

    @Test
    void rotateInDegreesIsTheSameAsAddingRadians() {
        /*
         * The buffer holds radians and the typed helper takes degrees, which is the one
         * place the two units meet. If they ever disagreed, head tracking would be off
         * by a factor of fifty-seven and a clip would be the thing that looked broken.
         */
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose degrees = new Pose(skeleton);
        degrees.rotate(head, 15.0f, 25.0f, 35.0f);
        degrees.update();

        Pose radians = new Pose(skeleton);
        radians.add(head, Skeleton.ROTATION,
                (float) Math.toRadians(15.0),
                (float) Math.toRadians(25.0),
                (float) Math.toRadians(35.0));
        radians.update();

        assertTrue(degrees.matrix(head).equals(radians.matrix(head), TOLERANCE));
    }

    @Test
    void aScaleOfOneLeavesABoneExactlyWhereItWas() {
        /*
         * The delta-from-one storage earns its keep here. A caller writes the factor
         * Blockbench shows; a pose that stored the factor directly would have to fill
         * with ones, and the moment anything forgot, every unmentioned bone would
         * collapse to a point.
         */
        Skeleton skeleton = rig();
        Matrix4f[] rest = skeleton.restWorldMatrices();

        Pose pose = new Pose(skeleton);
        pose.scale(skeleton.indexOf(Pose.HEAD_BONE), 1.0f, 1.0f, 1.0f);
        pose.update();

        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE),
                    "bone " + bone + " moved for a scale of one");
        }
    }

    @Test
    void translationMovesABoneWithoutTurningIt() {
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose pose = new Pose(skeleton);
        pose.translate(head, 0.0f, 0.25f, 0.0f);
        pose.update();

        Vector3f ahead = pose.matrix(head).transformPosition(new Vector3f(0.0f, 2.0f, -1.0f));

        assertEquals(0.0f, ahead.x, TOLERANCE, "a translation does not turn a head");
        assertEquals(-1.0f, ahead.z, TOLERANCE, "nor does it swing it out of the front");
        assertEquals(2.25f, ahead.y, TOLERANCE, "it lifts it by exactly what was asked");
    }

    @Test
    void resetClearsAllThreeChannelsAndNotJustRotation() {
        /*
         * The failure this catches is a reset that still knows only about rotation:
         * a clip's last translation would survive into the next frame, and the drift
         * would accumulate for as long as anything kept playing.
         */
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);

        Pose pose = new Pose(skeleton);
        pose.rotate(head, 20.0f, 20.0f, 20.0f);
        pose.translate(head, 0.5f, 0.5f, 0.5f);
        pose.scale(head, 2.0f, 2.0f, 2.0f);
        pose.update();
        pose.reset();
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE),
                    "bone " + bone + " kept last frame's pose");
        }
    }

    @Test
    void theThreeChannelsDoNotLeakIntoEachOther() {
        /*
         * Nine floats a bone, interleaved, addressed by an offset a baked clip resolves
         * once. An offset that was wrong by three would write a rotation into a
         * translation, which does not throw and does not look like an indexing bug.
         */
        Skeleton skeleton = rig();
        int head = skeleton.indexOf(Pose.HEAD_BONE);
        int torso = skeleton.indexOf("torso");

        Pose pose = new Pose(skeleton);
        pose.translate(head, 0.5f, 0.0f, 0.0f);
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        assertTrue(pose.matrix(torso).equals(rest[torso], TOLERANCE),
                "the torso is above the head in the tree and should not have moved");

        Vector3f moved = pose.matrix(head).transformPosition(new Vector3f(0.0f, 2.0f, 0.0f));
        assertEquals(0.5f, moved.x, TOLERANCE);
        assertEquals(2.0f, moved.y, TOLERANCE, "an X translation stays out of Y");
    }

    // ===============================================================
    // Models that do not have a head
    // ===============================================================

    @Test
    void aModelWithNoHeadBoneSimplyDoesNotTurnOne() {
        /*
         * A barrel has no head, and asking it to look at something should be a no-op
         * rather than an exception on the render thread.
         */
        Skeleton skeleton = Skeleton.from(model(
                new RawGroupBone("root", -1, vec(0, 0, 0), vec(0, 0, 0), false, List.of())),
                "barrel.strentity");

        Pose pose = new Pose(skeleton);
        pose.look(skeleton.indexOf(Pose.HEAD_BONE), 90.0f, 45.0f);
        pose.update();

        assertTrue(pose.matrix(0).equals(skeleton.restWorldMatrices()[0], TOLERANCE));
    }

    @Test
    void anOutOfRangeBoneIsIgnored() {
        Skeleton skeleton = rig();
        Pose pose = new Pose(skeleton);

        pose.rotate(-1, 10.0f, 10.0f, 10.0f);
        pose.rotate(skeleton.size() + 5, 10.0f, 10.0f, 10.0f);
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE));
        }
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** A small humanoid: root, torso, an arm, a head two blocks up, and a face on it. */
    private static Skeleton rig() {
        return Skeleton.from(model(
                new RawGroupBone("root", -1, vec(0, 0, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("torso", 0, vec(0, BLOCK, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("armR", 1, vec(BLOCK / 2, BLOCK, 0),
                        vec(0, 0, 12.5f), false, List.of()),
                new RawGroupBone("head", 1, vec(0, BLOCK * 2, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("face", 3, vec(0, BLOCK * 2, -BLOCK / 4),
                        vec(0, 0, 0), false, List.of())),
                "rig.strentity");
    }

    private static RawModel model(RawGroupBone... bones) {
        return new RawModel(510, "strata:rig", null, vec(0, 0, 0), vec(0, 0, 0),
                List.of(), List.of(), List.of(bones), List.of(), List.of(), List.of());
    }

    private static Vec3f vec(float x, float y, float z) {
        return new Vec3f(x, y, z);
    }
}
