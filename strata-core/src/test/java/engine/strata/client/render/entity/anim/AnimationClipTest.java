package engine.strata.client.render.entity.anim;

import engine.strata.client.render.entity.format.RawAnimation.Interpolation;
import engine.strata.client.render.entity.format.RawAnimation.LoopMode;
import engine.strata.client.render.entity.format.RawAnimation.Property;
import engine.strata.client.render.entity.format.RawAnimation.RawBezier;
import engine.strata.client.render.entity.format.RawAnimation.RawChannel;
import engine.strata.client.render.entity.format.RawAnimation.RawClip;
import engine.strata.client.render.entity.format.RawAnimation.RawKey;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.common.util.Vec3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// AnimationClipTest
// ===============================================================

/**
 * Baking a clip and sampling it, which is arithmetic over plain arrays and needs
 * no window.
 *
 * <p>Two things are under test and they fail differently. The <b>bake</b> turns
 * the file's units into the pose's, once, and a bake that got a conversion
 * backwards produces an animation that is wrong by a constant factor everywhere
 * &mdash; loud, and easy to find. The <b>sampler</b> has to reproduce
 * Blockbench's own curve rules, and a sampler that got one subtly wrong produces
 * an animation that is right at every keyframe and wrong between them, which
 * looks like bad authoring rather than a bug.
 */
final class AnimationClipTest {

    private static final float TOLERANCE = 0.0001f;

    /** One block, in authored model units. */
    private static final float BLOCK = 32.0f;

    // ===============================================================
    // Units, converted once
    // ===============================================================

    @Test
    void rotationBecomesRadians() {
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(0.0f, 0.0f, 0.0f, 0.0f),
                key(1.0f, 90.0f, 0.0f, 0.0f));

        float[] out = new float[3];
        channel.sample(1.0f, 0, out);

        assertEquals((float) Math.PI / 2.0f, out[0], TOLERANCE,
                "ninety degrees on the wire is a quarter turn in radians");
    }

    @Test
    void positionBecomesBlocks() {
        Channel channel = bakeChannel("head", Property.POSITION, Interpolation.LINEAR,
                key(0.0f, 0.0f, 0.0f, 0.0f),
                key(1.0f, 0.0f, BLOCK * 2, 0.0f));

        float[] out = new float[3];
        channel.sample(1.0f, 0, out);

        assertEquals(2.0f, out[1], TOLERANCE,
                "sixty-four model units is two blocks, converted at bake and not per frame");
    }

    @Test
    void scaleBecomesADeltaFromOne() {
        /*
         * The conversion that makes a pose clear itself with a zero-fill. An absolute
         * factor of one has to arrive as nothing at all, or a clip that scales one bone
         * would collapse every bone it never mentioned.
         */
        Channel channel = bakeChannel("head", Property.SCALE, Interpolation.LINEAR,
                key(0.0f, 1.0f, 1.0f, 1.0f),
                key(1.0f, 1.0f, 1.5f, 1.0f));

        float[] out = new float[3];
        channel.sample(0.0f, 0, out);
        assertEquals(0.0f, out[1], TOLERANCE, "a factor of one is a delta of nought");

        channel.sample(1.0f, 0, out);
        assertEquals(0.5f, out[1], TOLERANCE, "a factor of one and a half is a delta of a half");
    }

    @Test
    void aChannelResolvesToTheBoneItNames() {
        Skeleton skeleton = rig();
        Channel channel = Channel.bake(
                rawChannel("armR", Property.ROTATION, Interpolation.LINEAR,
                        key(0.0f, 0.0f, 0.0f, 0.0f)),
                skeleton, LoopMode.ONCE);

        assertEquals(skeleton.indexOf("armR"), channel.bone());
        assertEquals(Skeleton.ROTATION, channel.poseOffset());
    }

    // ===============================================================
    // Between keyframes
    // ===============================================================

    @Test
    void linearIsAStraightLineBetweenTheTwoValues() {
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(0.0f, 0.0f, 0.0f, 0.0f),
                key(2.0f, 90.0f, 0.0f, 0.0f));

        float[] out = new float[3];
        channel.sample(1.0f, 0, out);

        assertEquals(Math.toRadians(45.0), out[0], TOLERANCE);
    }

    @Test
    void stepHoldsUntilTheNextKeyframeIsReached() {
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.STEP,
                key(0.0f, Interpolation.STEP, 0.0f, 0.0f, 0.0f),
                key(1.0f, Interpolation.STEP, 90.0f, 0.0f, 0.0f));

        float[] out = new float[3];

        channel.sample(0.99f, 0, out);
        assertEquals(0.0f, out[0], TOLERANCE, "still holding the first value");

        channel.sample(1.0f, 0, out);
        assertEquals(Math.toRadians(90.0), out[0], TOLERANCE, "and only then jumps");
    }

    @Test
    void catmullRomCurvesRatherThanCuttingTheCorner() {
        /*
         * Blockbench builds a THREE.SplineCurve and reads the y of a point on it. That
         * lands on the standard uniform Catmull-Rom over the same four values, which is
         * what this reproduces - and the number below is the one that formula gives,
         * not one chosen to match the implementation.
         */
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.CATMULLROM,
                key(0.0f, Interpolation.CATMULLROM, 0.0f, 0.0f, 0.0f),
                key(1.0f, Interpolation.CATMULLROM, 1.0f, 0.0f, 0.0f),
                key(2.0f, Interpolation.CATMULLROM, 0.0f, 0.0f, 0.0f));

        float[] out = new float[3];
        channel.sample(0.5f, 0, out);

        assertEquals(Math.toRadians(0.5625), out[0], TOLERANCE,
                "a spline overshoots a straight line into the turn");
    }

    @Test
    void bezierEasesAndStillLandsOnBothKeyframes() {
        /*
         * A symmetric ease-in-out: both handles reach halfway across the segment with
         * no value offset, which is the shape the graph editor draws for a smooth start
         * and stop.
         */
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.BEZIER,
                bezierKey(0.0f, 0.0f, 0.5f),
                bezierKey(1.0f, 1.0f, -0.5f));

        float[] out = new float[3];

        channel.sample(0.0f, 0, out);
        assertEquals(0.0f, out[0], TOLERANCE, "it starts where it was keyed");

        channel.sample(1.0f, 0, out);
        assertEquals(Math.toRadians(1.0), out[0], TOLERANCE, "and ends there too");

        channel.sample(0.5f, 0, out);
        assertEquals(Math.toRadians(0.5), out[0], 0.001f,
                "a symmetric ease is halfway at halfway");

        channel.sample(0.25f, 0, out);
        assertTrue(out[0] < Math.toRadians(0.15),
                "and well behind a straight line a quarter of the way in, or it is not easing");
    }

    @Test
    void aSegmentEasesWhenEitherOfItsEndsAsksTo() {
        /*
         * Blockbench decides a segment's curve from both of its keyframes, not just the
         * left one: a linear key followed by a bezier key still eases, because the
         * right key's incoming handle is a statement about this segment. Taking only
         * the left key's mode would silently flatten every ease-in in every clip.
         */
        Channel channel = bakeChannel("head", Property.ROTATION, null,
                key(0.0f, Interpolation.LINEAR, 0.0f, 0.0f, 0.0f),
                bezierKey(1.0f, 1.0f, -0.9f));

        float[] out = new float[3];
        channel.sample(0.5f, 0, out);

        assertFalse(Math.abs(out[0] - Math.toRadians(0.5)) < 0.001f,
                "a straight line here would mean the right key's handle was ignored");
    }

    // ===============================================================
    // Two values at one instant
    // ===============================================================

    @Test
    void aDiscontinuityFlipsOnlyOnceThePlayheadIsPastIt() {
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(0.0f, 0.0f, 0.0f, 0.0f),
                keyWithPost(1.0f, 10.0f, 90.0f),
                key(2.0f, 90.0f, 0.0f, 0.0f));

        float[] out = new float[3];

        channel.sample(1.0f, 0, out);
        assertEquals(Math.toRadians(10.0), out[0], TOLERANCE,
                "landing on the keyframe takes the value it is approached with");

        channel.sample(1.5f, 0, out);
        assertTrue(out[0] > Math.toRadians(89.0),
                "and the segment after it starts from the value it leaves with");
    }

    // ===============================================================
    // Off the ends
    // ===============================================================

    @Test
    void beforeTheFirstKeyframeAndAfterTheLastAreBothHolds() {
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(1.0f, 10.0f, 0.0f, 0.0f),
                key(2.0f, 20.0f, 0.0f, 0.0f));

        float[] out = new float[3];

        channel.sample(0.0f, 0, out);
        assertEquals(Math.toRadians(10.0), out[0], TOLERANCE);

        channel.sample(9.0f, 0, out);
        assertEquals(Math.toRadians(20.0), out[0], TOLERANCE);
    }

    // ===============================================================
    // The cursor
    // ===============================================================

    @Test
    void samplingForwardsWithACursorAgreesWithSamplingCold() {
        /*
         * The cursor is the whole reason sampling is cheap, and it is also the one part
         * that can silently disagree with itself: a cursor that advanced one place too
         * far reads the next segment's curve, which is wrong only between keyframes and
         * therefore invisible at every value a person would check by hand.
         */
        Channel channel = manyKeys();

        int cursor = 0;
        float[] warm = new float[3];
        float[] cold = new float[3];

        for (float time = 0.0f; time <= 4.0f; time += 0.037f) {
            cursor = channel.sample(time, cursor, warm);
            channel.sample(time, 0, cold);
            assertEquals(cold[0], warm[0], TOLERANCE, "disagreed at t=" + time);
        }
    }

    @Test
    void timeMovingBackwardsFallsBackToASearch() {
        /* What a loop does every cycle, and what scrubbing a timeline does constantly. */
        Channel channel = manyKeys();

        float[] out = new float[3];
        int cursor = channel.sample(3.9f, 0, out);
        float atEnd = out[0];

        cursor = channel.sample(0.5f, cursor, out);
        float afterWrap = out[0];

        channel.sample(0.5f, 0, out);
        assertEquals(out[0], afterWrap, TOLERANCE,
                "a wrapped playhead reads the same value a cold sample does");
        assertFalse(Math.abs(atEnd - afterWrap) < TOLERANCE,
                "and this fixture must actually differ across the two times");
    }

    // ===============================================================
    // Bake-time decisions
    // ===============================================================

    @Test
    void keyframesAreOrderedEvenWhenTheFileIsNot() {
        /*
         * The exporter sorts them and this sorts them again, because the cursor is built
         * entirely on time increasing along the array. An unordered channel would not
         * throw - it would walk backwards through a curve it thought it was advancing
         * along, and stutter in a way that reads as a network problem.
         */
        Channel channel = bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(2.0f, 20.0f, 0.0f, 0.0f),
                key(0.0f, 0.0f, 0.0f, 0.0f),
                key(1.0f, 10.0f, 0.0f, 0.0f));

        float[] out = new float[3];
        channel.sample(1.0f, 0, out);

        assertEquals(Math.toRadians(10.0), out[0], TOLERANCE);
    }

    @Test
    void aChannelKnowsWhetherItsKeysShareOneMode() {
        Channel uniform = bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(0.0f, 0.0f, 0.0f, 0.0f),
                key(1.0f, 1.0f, 0.0f, 0.0f));
        assertTrue(uniform.isUniform());

        Channel mixed = bakeChannel("head", Property.ROTATION, null,
                key(0.0f, Interpolation.STEP, 0.0f, 0.0f, 0.0f),
                key(1.0f, Interpolation.LINEAR, 1.0f, 0.0f, 0.0f));
        assertFalse(mixed.isUniform());
    }

    @Test
    void aChannelNamingABoneTheModelDoesNotHaveIsDroppedRatherThanKept() {
        /*
         * A crate has no tail. Refusing the whole clip would make one absent bone fatal;
         * keeping the channel would sample it three hundred times a frame to write into
         * bone minus one.
         */
        RawClip raw = new RawClip("wag", 1.0f, LoopMode.LOOP, List.of(
                rawChannel("tail", Property.ROTATION, Interpolation.LINEAR,
                        key(0.0f, 0.0f, 0.0f, 0.0f)),
                rawChannel("head", Property.ROTATION, Interpolation.LINEAR,
                        key(0.0f, 0.0f, 0.0f, 0.0f))),
                List.of());

        AnimationClip clip = AnimationClip.bake(raw, rig(), "wag.stranim");

        assertEquals(1, clip.channelCount(), "the tail channel went, the head channel stayed");
        assertEquals("head", clip.channel(0).targetName());
    }

    // ===============================================================
    // The timeline
    // ===============================================================

    @Test
    void aLoopingClipWrapsAndTheOthersHold() {
        AnimationClip looping = clipOf(LoopMode.LOOP);
        assertEquals(0.5f, looping.timeAt(2.5f), TOLERANCE, "two seconds in wraps to a half");
        assertFalse(looping.hasFinished(99.0f), "a looping clip never finishes");

        AnimationClip once = clipOf(LoopMode.ONCE);
        assertEquals(2.0f, once.timeAt(2.5f), TOLERANCE, "and this one stops at its end");
        assertTrue(once.hasFinished(2.5f));

        AnimationClip hold = clipOf(LoopMode.HOLD);
        assertEquals(2.0f, hold.timeAt(9.0f), TOLERANCE);
    }

    @Test
    void aZeroLengthClipDoesNotDivideByItsOwnDuration() {
        AnimationClip empty = AnimationClip.bake(
                new RawClip("still", 0.0f, LoopMode.LOOP, List.of(), List.of()),
                rig(), "still.stranim");

        assertEquals(0.0f, empty.timeAt(5.0f), TOLERANCE);
        assertFalse(empty.hasFinished(5.0f));
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static Channel bakeChannel(String bone, Property property,
                                       Interpolation hint, RawKey... keys) {
        return Channel.bake(rawChannel(bone, property, hint, keys), rig(), LoopMode.ONCE);
    }

    private static RawChannel rawChannel(String bone, Property property,
                                         Interpolation hint, RawKey... keys) {
        return new RawChannel(bone, 0, property, hint, List.of(keys));
    }

    private static AnimationClip clipOf(LoopMode loop) {
        return AnimationClip.bake(
                new RawClip("c", 2.0f, loop, List.of(
                        rawChannel("head", Property.ROTATION, Interpolation.LINEAR,
                                key(0.0f, 0.0f, 0.0f, 0.0f),
                                key(2.0f, 90.0f, 0.0f, 0.0f))),
                        List.of()),
                rig(), "c.stranim");
    }

    /** A channel with enough keyframes that a cursor has somewhere to go wrong. */
    private static Channel manyKeys() {
        return bakeChannel("head", Property.ROTATION, Interpolation.LINEAR,
                key(0.0f, 0.0f, 0.0f, 0.0f),
                key(0.7f, 25.0f, 0.0f, 0.0f),
                key(1.4f, -10.0f, 0.0f, 0.0f),
                key(2.1f, 60.0f, 0.0f, 0.0f),
                key(3.0f, 5.0f, 0.0f, 0.0f),
                key(4.0f, 40.0f, 0.0f, 0.0f));
    }

    private static RawKey key(float time, float x, float y, float z) {
        return key(time, Interpolation.LINEAR, x, y, z);
    }

    private static RawKey key(float time, Interpolation mode, float x, float y, float z) {
        return new RawKey(time, mode, new Vec3f(x, y, z), null, null);
    }

    private static RawKey keyWithPost(float time, float value, float post) {
        return new RawKey(time, Interpolation.LINEAR,
                new Vec3f(value, 0.0f, 0.0f), new Vec3f(post, 0.0f, 0.0f), null);
    }

    /**
     * A bezier keyframe whose handle reaches {@code handleTime} seconds along X
     * with no value offset, which is the plain ease the graph editor draws.
     */
    private static RawKey bezierKey(float time, float value, float handleTime) {
        Vec3f zero = new Vec3f(0.0f, 0.0f, 0.0f);
        Vec3f left = new Vec3f(Math.min(handleTime, 0.0f), 0.0f, 0.0f);
        Vec3f right = new Vec3f(Math.max(handleTime, 0.0f), 0.0f, 0.0f);
        return new RawKey(time, Interpolation.BEZIER, new Vec3f(value, 0.0f, 0.0f), null,
                new RawBezier(left, zero, right, zero));
    }

    /** The same small humanoid the pose tests use: root, torso, an arm, a head, a face. */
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
