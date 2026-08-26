package engine.strata.client.render.entity.anim;

import engine.strata.client.render.entity.format.RawAnimation.Interpolation;
import engine.strata.client.render.entity.format.RawAnimation.LoopMode;
import engine.strata.client.render.entity.format.RawAnimation.Property;
import engine.strata.client.render.entity.format.RawAnimation.RawChannel;
import engine.strata.client.render.entity.format.RawAnimation.RawClip;
import engine.strata.client.render.entity.format.RawAnimation.RawKey;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.client.render.entity.pose.Pose;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ClipPlayerTest
// ===============================================================

/**
 * A playhead over a clip, and what it writes into a pose.
 *
 * <p>The seam this exists to defend is the one that made
 * {@link engine.strata.client.render.entity.EntitySelection} testable: the
 * decision &mdash; what is playing, how far in, and what values that produces
 * &mdash; is separated from the submission, so the poses a clip produces at given
 * times can be asserted with no device, no window and no world.
 */
final class ClipPlayerTest {

    private static final float TOLERANCE = 0.0001f;

    /** One block, in authored model units. */
    private static final float BLOCK = 32.0f;

    // ===============================================================
    // Playing
    // ===============================================================

    @Test
    void aPlayerWithNothingPlayingLeavesThePoseAlone() {
        Skeleton skeleton = rig();
        Pose pose = new Pose(skeleton);
        ClipPlayer player = new ClipPlayer();

        assertFalse(player.sampleInto(pose));

        pose.update();
        Matrix4f[] rest = skeleton.restWorldMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE));
        }
    }

    @Test
    void aClipWritesItsSampledValuesIntoThePose() {
        Skeleton skeleton = rig();
        ClipPlayer player = new ClipPlayer();
        player.play(clip(LoopMode.LOOP));

        player.seek(1.0f);

        Pose sampled = new Pose(skeleton);
        assertTrue(player.sampleInto(sampled));
        sampled.update();

        /* At one second the clip is a quarter turn of yaw on the head, and nothing else. */
        Pose expected = new Pose(skeleton);
        expected.rotate(skeleton.indexOf("head"), 0.0f, 90.0f, 0.0f);
        expected.update();

        int head = skeleton.indexOf("head");
        assertTrue(sampled.matrix(head).equals(expected.matrix(head), TOLERANCE));
    }

    @Test
    void advancingMovesThePlayheadAndSpeedScalesIt() {
        ClipPlayer player = new ClipPlayer();
        player.play(clip(LoopMode.LOOP));

        player.advance(0.5f);
        assertEquals(0.5f, player.elapsed(), TOLERANCE);

        player.setSpeed(2.0f);
        player.advance(0.5f);
        assertEquals(1.5f, player.elapsed(), TOLERANCE, "a second at double speed is two");
    }

    @Test
    void aLoopingClipWrapsAndANonLoopingOneReportsThatItFinished() {
        ClipPlayer looping = new ClipPlayer();
        looping.play(clip(LoopMode.LOOP));
        looping.seek(5.5f);

        assertEquals(1.5f, looping.time(), TOLERANCE, "five and a half wraps into a two-second clip");
        assertFalse(looping.hasFinished());

        ClipPlayer once = new ClipPlayer();
        once.play(clip(LoopMode.ONCE));
        once.seek(5.5f);

        assertEquals(2.0f, once.time(), TOLERANCE);
        assertTrue(once.hasFinished());
    }

    @Test
    void aFinishedClipStillWritesItsFinalPose() {
        /*
         * A landing recovery that vanished the instant it completed would snap the
         * character to bind pose for a frame. Whether it should still be playing is the
         * caller's question; while it is, it has a pose.
         */
        Skeleton skeleton = rig();
        int head = skeleton.indexOf("head");

        /* Ends turned rather than back where it started, or "held" and "rest" agree. */
        RawClip raw = new RawClip("turnAndStay", 1.0f, LoopMode.ONCE, List.of(
                channel("head", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f),
                        key(1.0f, 0.0f, 90.0f, 0.0f))),
                List.of());

        ClipPlayer player = new ClipPlayer();
        player.play(AnimationClip.bake(raw, skeleton, "held.stranim"));
        player.seek(99.0f);

        Pose pose = new Pose(skeleton);
        assertTrue(player.sampleInto(pose));
        pose.update();

        Pose expected = new Pose(skeleton);
        expected.rotate(head, 0.0f, 90.0f, 0.0f);
        expected.update();

        assertTrue(pose.matrix(head).equals(expected.matrix(head), TOLERANCE),
                "the head is still where the clip left it");
    }

    @Test
    void restartingAClipRewindsIt() {
        ClipPlayer player = new ClipPlayer();
        player.play(clip(LoopMode.LOOP));
        player.advance(1.5f);
        player.play(clip(LoopMode.LOOP));

        assertEquals(0.0f, player.elapsed(), TOLERANCE);
    }

    @Test
    void twoEntitiesPlayingOneClipKeepSeparatePlayheads() {
        /*
         * The clip is shared and immutable; the playhead and the per-channel cursors are
         * not. A cursor that lived on the channel would be trampled by every other
         * entity playing the same animation at a different moment.
         */
        AnimationClip shared = clip(LoopMode.LOOP);

        ClipPlayer ahead = new ClipPlayer();
        ahead.play(shared);
        ahead.advance(1.5f);

        ClipPlayer behind = new ClipPlayer();
        behind.play(shared);
        behind.advance(0.25f);

        assertEquals(1.5f, ahead.elapsed(), TOLERANCE);
        assertEquals(0.25f, behind.elapsed(), TOLERANCE);
    }

    // ===============================================================
    // The layer stack of section 12
    // ===============================================================

    @Test
    void aClipAndAHeadLookComposeRatherThanOverwriteEachOther() {
        /*
         * Section 12 fixes the order - clip layers first, then procedural corrections
         * like head-look, then the tree walk. Because a pose adds rather than assigns,
         * the head-look wins its argument with the clip's own head channel by arriving
         * second, not by clearing what came before.
         */
        Skeleton skeleton = rig();
        int head = skeleton.indexOf("head");

        ClipPlayer player = new ClipPlayer();
        player.play(clip(LoopMode.LOOP));
        player.seek(1.0f);

        Pose composed = new Pose(skeleton);
        player.sampleInto(composed);
        composed.look(head, 30.0f, 0.0f);
        composed.update();

        /* Ninety degrees of clip and thirty of head-look, which look() negates. */
        Pose expected = new Pose(skeleton);
        expected.rotate(head, 0.0f, 90.0f - 30.0f, 0.0f);
        expected.update();

        assertTrue(composed.matrix(head).equals(expected.matrix(head), TOLERANCE),
                "the two contributors should have summed");
    }

    @Test
    void aClipDoesNotDisturbBonesItSaysNothingAbout() {
        Skeleton skeleton = rig();
        Matrix4f[] rest = skeleton.restWorldMatrices();

        ClipPlayer player = new ClipPlayer();
        player.play(clip(LoopMode.LOOP));
        player.seek(1.0f);

        Pose pose = new Pose(skeleton);
        player.sampleInto(pose);
        pose.update();

        for (String untouched : new String[] {"root", "torso", "armR"}) {
            int bone = skeleton.indexOf(untouched);
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE),
                    untouched + " moved for a clip that never mentions it");
        }
    }

    @Test
    void aClipDrivingAllThreeChannelsWritesAllThree() {
        Skeleton skeleton = rig();
        int head = skeleton.indexOf("head");

        RawClip raw = new RawClip("full", 1.0f, LoopMode.HOLD, List.of(
                channel("head", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f), key(1.0f, 0.0f, 90.0f, 0.0f)),
                channel("head", Property.POSITION,
                        key(0.0f, 0.0f, 0.0f, 0.0f), key(1.0f, 0.0f, BLOCK / 2, 0.0f)),
                channel("head", Property.SCALE,
                        key(0.0f, 1.0f, 1.0f, 1.0f), key(1.0f, 2.0f, 2.0f, 2.0f))),
                List.of());

        ClipPlayer player = new ClipPlayer();
        player.play(AnimationClip.bake(raw, skeleton, "full.stranim"));
        player.seek(1.0f);

        Pose sampled = new Pose(skeleton);
        player.sampleInto(sampled);
        sampled.update();

        Pose expected = new Pose(skeleton);
        expected.rotate(head, 0.0f, 90.0f, 0.0f);
        expected.translate(head, 0.0f, 0.5f, 0.0f);
        expected.scale(head, 2.0f, 2.0f, 2.0f);
        expected.update();

        assertTrue(sampled.matrix(head).equals(expected.matrix(head), TOLERANCE),
                "rotation, translation and scale should all have arrived");
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** Two seconds of the head turning a quarter turn and back. */
    private static AnimationClip clip(LoopMode loop) {
        RawClip raw = new RawClip("turn", 2.0f, loop, List.of(
                channel("head", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f),
                        key(1.0f, 0.0f, 90.0f, 0.0f),
                        key(2.0f, 0.0f, 0.0f, 0.0f))),
                List.of());
        return AnimationClip.bake(raw, rig(), "turn.stranim");
    }

    private static RawChannel channel(String bone, Property property, RawKey... keys) {
        return new RawChannel(bone, 0, property, Interpolation.LINEAR, List.of(keys));
    }

    private static RawKey key(float time, float x, float y, float z) {
        return new RawKey(time, Interpolation.LINEAR, new Vec3f(x, y, z), null, null);
    }

    /** The same small humanoid the pose tests use. */
    private static Skeleton rig() {
        return Skeleton.from(new RawModel(510, "strata:rig", null,
                new Vec3f(0, 0, 0), new Vec3f(0, 0, 0),
                List.of(), List.of(), List.of(
                new RawGroupBone("root", -1, vec(0, 0, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("torso", 0, vec(0, BLOCK, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("armR", 1, vec(BLOCK / 2, BLOCK, 0),
                        vec(0, 0, 12.5f), false, List.of()),
                new RawGroupBone("head", 1, vec(0, BLOCK * 2, 0),
                        vec(0, 0, 0), false, List.of()),
                new RawGroupBone("face", 3, vec(0, BLOCK * 2, -BLOCK / 4),
                        vec(0, 0, 0), false, List.of())),
                List.of(), List.of(), List.of()),
                "rig.strentity");
    }

    private static Vec3f vec(float x, float y, float z) {
        return new Vec3f(x, y, z);
    }
}
