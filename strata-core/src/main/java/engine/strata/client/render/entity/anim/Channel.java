package engine.strata.client.render.entity.anim;

import engine.strata.client.render.RenderUtils;
import engine.strata.client.render.entity.format.RawAnimation.Interpolation;
import engine.strata.client.render.entity.format.RawAnimation.LoopMode;
import engine.strata.client.render.entity.format.RawAnimation.Property;
import engine.strata.client.render.entity.format.RawAnimation.RawBezier;
import engine.strata.client.render.entity.format.RawAnimation.RawChannel;
import engine.strata.client.render.entity.format.RawAnimation.RawKey;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.common.util.Vec3f;

import java.util.ArrayList;
import java.util.List;

/**
 * One property of one bone, baked and ready to sample.
 *
 * <p>Everything a sample would otherwise have to work out has been worked out
 * once: the bone name is an index, the property is the offset into a
 * {@link engine.strata.client.render.entity.pose.Pose}'s buffer, degrees are
 * radians, model units are blocks, an absolute scale is a delta from one, and
 * the keyframes are in time order.
 *
 * <h2>Flat arrays, six values a key</h2>
 *
 * <p>Times, values and modes live in parallel primitive arrays rather than a list
 * of keyframe objects. Three hundred entities sampling twenty channels apiece is
 * six thousand samples a frame, and an object per keyframe would make every one
 * of them a pointer chase.
 *
 * <p>Each key holds <em>six</em> values: the three it is approached with and the
 * three it leaves with. Blockbench allows a keyframe two data points so that an
 * instant pop can be authored without splitting the channel, and the second is
 * usually the same as the first &mdash; but storing both unconditionally means a
 * segment reads {@code outgoing(i)} and {@code incoming(i+1)} by index, with no
 * branch and no null check on the hot path. Twenty-four bytes a key is a cheaper
 * price than a test per sample.
 *
 * <h2>Where the rules come from</h2>
 *
 * <p>The segment rules below are Blockbench's, transcribed from its own
 * {@code BoneAnimator.interpolate}. They are not a reasonable-looking
 * reconstruction: a clip is authored against the editor's viewport and nothing
 * else, so any rule the engine invented would be a rule the author never saw.
 */
public final class Channel {

    /**
     * How close a sample has to be to a keyframe to count as landing on it — Blockbench's
     * own {@code 1/1200}, a twentieth of a frame at its default rate. A sample that lands
     * on a keyframe takes that keyframe's <em>incoming</em> value, so a discontinuity flips
     * only once the playhead is strictly past it.
     */
    private static final float EPSILON = 1.0f / 1200.0f;

    /** Iterations of bisection used to invert a bezier segment's time curve. */
    private static final int BEZIER_ITERATIONS = 24;

    /**
     * Held once: {@link Enum#values()} hands out a defensive copy on every call, and this
     * is read twice per sample.
     */
    private static final Interpolation[] MODES = Interpolation.values();

    private final String targetName;
    private final int bone;
    private final int poseOffset;
    private final Property property;

    /** Key times in seconds, ascending. */
    private final float[] times;

    /** Six per key: incoming XYZ then outgoing XYZ, in the pose's units. */
    private final float[] values;

    /** One {@link Interpolation} ordinal per key. */
    private final byte[] modes;

    /**
     * Twelve per key — left time, left value, right time, right value — or {@code null}
     * when no key in this channel is a bezier.
     */
    private final float[] handles;

    /** True when every key shares {@code modes[0]}, which is the common case. */
    private final boolean uniform;

    /**
     * Whether a Catmull-Rom segment at either end may borrow its outer control point from
     * the other end of the channel. The clip's business rather than the channel's, but it
     * lives here because this is where a spline reaches for a point it does not have — and
     * a looping walk cycle whose spline does not wrap has a flat spot at the seam, once per
     * cycle, forever.
     */
    private final boolean loopWraps;

    private Channel(String targetName, int bone, int poseOffset, Property property,
                    float[] times, float[] values, byte[] modes, float[] handles,
                    boolean uniform, boolean loopWraps) {
        this.targetName = targetName;
        this.bone = bone;
        this.poseOffset = poseOffset;
        this.property = property;
        this.times = times;
        this.values = values;
        this.modes = modes;
        this.handles = handles;
        this.uniform = uniform;
        this.loopWraps = loopWraps;
    }

    // ===============================================================
    // Baking
    // ===============================================================

    /**
     * Bakes one parsed channel against a skeleton. The clip's {@code loop} mode decides
     * whether a spline at either end of this channel wraps around it.
     *
     * <p>A channel naming a bone the skeleton does not have bakes to a bone index of
     * {@code -1} rather than failing: the engine has no say in a rig's shape, and a clip
     * mentioning a tail on a model that has none should animate everything else. The caller
     * logs it once.
     */
    static Channel bake(RawChannel raw, Skeleton skeleton, LoopMode loop) {
        List<RawKey> keys = sortedByTime(raw.keys());
        int count = keys.size();

        /*
         * The two numbers that turn a file's units into the pose's: rotation degrees to
         * radians, position through the model-units-to-the-block conversion every other
         * coordinate has already had, and an absolute scale into the delta from one a pose
         * buffer holds.
         */
        float scale;
        float bias;
        int poseOffset;
        switch (raw.property()) {
            case ROTATION -> {
                scale = (float) (Math.PI / 180.0);
                bias = 0.0f;
                poseOffset = Skeleton.ROTATION;
            }
            case POSITION -> {
                scale = 1.0f / RenderUtils.MODEL_UNITS_PER_BLOCK;
                bias = 0.0f;
                poseOffset = Skeleton.TRANSLATION;
            }
            default -> {
                scale = 1.0f;
                bias = -1.0f;
                poseOffset = Skeleton.SCALE;
            }
        }

        float[] times = new float[count];
        float[] values = new float[count * 6];
        byte[] modes = new byte[count];

        boolean eases = false;
        for (RawKey key : keys) {
            if (key.bezier() != null) {
                eases = true;
                break;
            }
        }
        float[] handles = eases ? new float[count * 12] : null;

        for (int i = 0; i < count; i++) {
            RawKey key = keys.get(i);
            times[i] = key.time();
            modes[i] = (byte) key.interpolation().ordinal();

            writeTriple(values, i * 6, key.value(), scale, bias);
            writeTriple(values, i * 6 + 3, key.outgoing(), scale, bias);

            if (handles != null && key.bezier() != null) {
                RawBezier bezier = key.bezier();
                int h = i * 12;
                /*
                 * Handle times are seconds and pass through untouched. Handle values are
                 * offsets in the channel's own units, so they take the scale but not the
                 * bias — an offset on an absolute scale is the same offset on the delta.
                 */
                writeTriple(handles, h, bezier.leftTime(), 1.0f, 0.0f);
                writeTriple(handles, h + 3, bezier.leftValue(), scale, 0.0f);
                writeTriple(handles, h + 6, bezier.rightTime(), 1.0f, 0.0f);
                writeTriple(handles, h + 9, bezier.rightValue(), scale, 0.0f);
            }
        }

        boolean uniform = true;
        for (int i = 1; i < count; i++) {
            if (modes[i] != modes[0]) {
                uniform = false;
                break;
            }
        }

        int bone = skeleton.indexOf(raw.targetName());
        return new Channel(raw.targetName(), bone, poseOffset, raw.property(),
                times, values, modes, handles, uniform, loop == LoopMode.LOOP);
    }

    private static void writeTriple(float[] out, int at, Vec3f value, float scale, float bias) {
        out[at] = value.getX() * scale + bias;
        out[at + 1] = value.getY() * scale + bias;
        out[at + 2] = value.getZ() * scale + bias;
    }

    /**
     * Orders keyframes by time. The exporter already does, and this does it again, because
     * the sampler's cursor rests entirely on time increasing along the array — an unordered
     * channel would not throw, it would step backwards through a curve it believed it was
     * advancing along and produce a limb that stutters like a network problem.
     */
    private static List<RawKey> sortedByTime(List<RawKey> keys) {
        List<RawKey> sorted = new ArrayList<>(keys);
        sorted.sort((a, b) -> Float.compare(a.time(), b.time()));
        return sorted;
    }

    // ===============================================================
    // Sampling
    // ===============================================================

    /**
     * Samples this channel at {@code time} seconds from the clip's start, writing three
     * values into {@code out} in the pose's units and returning the cursor to pass back
     * next time.
     *
     * <p>The cursor is the index of the keyframe the last sample sat on or after. Playback
     * is overwhelmingly sequential, so it walks forward from there and almost always moves
     * nought or one place, falling back to a binary search only when time has moved
     * backwards — a loop, or a scrub. Paying a search per channel per frame to cover that
     * would be paying for the exception.
     */
    public int sample(float time, int cursor, float[] out) {
        int count = times.length;
        if (count == 0) {
            out[0] = 0.0f;
            out[1] = 0.0f;
            out[2] = 0.0f;
            return 0;
        }

        int i = locate(time, cursor);

        /* Before the first keyframe: hold its incoming value. */
        if (i < 0) {
            copy(values, 0, out);
            return 0;
        }

        /* On the last keyframe or past it: hold the value it leaves with. */
        if (i >= count - 1) {
            copy(values, (count - 1) * 6 + (time > times[count - 1] + EPSILON ? 3 : 0), out);
            return count - 1;
        }

        /*
         * Landing on a keyframe takes its incoming value, which is what makes a
         * discontinuity flip only once the playhead is strictly past it.
         */
        if (Math.abs(time - times[i]) <= EPSILON) {
            copy(values, i * 6, out);
            return i;
        }
        if (Math.abs(time - times[i + 1]) <= EPSILON) {
            copy(values, (i + 1) * 6, out);
            return i;
        }

        Interpolation before = MODES[modes[i]];

        /* A stepped keyframe holds until the next one is reached. */
        if (before == Interpolation.STEP) {
            copy(values, i * 6 + 3, out);
            return i;
        }

        float span = times[i + 1] - times[i];
        float alpha = span > 0.0f ? (time - times[i]) / span : 0.0f;
        Interpolation after = MODES[modes[i + 1]];

        /*
         * Which curve a segment takes is decided by both of its ends, and the order of
         * these tests is Blockbench's: linear only when the left key is linear and the
         * right is linear or stepped, then Catmull-Rom if either end asks for it, then
         * bezier. A left-linear, right-bezier segment eases, because the right key's
         * incoming handle is a statement about this segment.
         */
        if (before == Interpolation.LINEAR
                && (after == Interpolation.LINEAR || after == Interpolation.STEP)) {
            lerp(i, alpha, out);
        } else if (before == Interpolation.CATMULLROM || after == Interpolation.CATMULLROM) {
            catmullRom(i, alpha, out);
        } else if (before == Interpolation.BEZIER || after == Interpolation.BEZIER) {
            bezier(i, time, out);
        } else {
            lerp(i, alpha, out);
        }
        return i;
    }

    /**
     * The index of the keyframe at or before {@code time}, or {@code -1} when {@code time}
     * precedes the first.
     */
    private int locate(float time, int cursor) {
        int count = times.length;
        int i = cursor < 0 || cursor >= count ? 0 : cursor;

        if (time >= times[i]) {
            while (i + 1 < count && time >= times[i + 1]) {
                i++;
            }
            return i;
        }

        /* Time moved backwards. A loop wrapped, or somebody scrubbed. */
        if (time < times[0]) {
            return -1;
        }
        int low = 0;
        int high = count - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (times[mid] <= time) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return low;
    }

    private static void copy(float[] from, int at, float[] out) {
        out[0] = from[at];
        out[1] = from[at + 1];
        out[2] = from[at + 2];
    }

    /** Straight line from what key {@code i} leaves with to what {@code i+1} arrives at. */
    private void lerp(int i, float alpha, float[] out) {
        int a = i * 6 + 3;
        int b = (i + 1) * 6;
        for (int axis = 0; axis < 3; axis++) {
            out[axis] = values[a + axis] + (values[b + axis] - values[a + axis]) * alpha;
        }
    }

    /**
     * A uniform Catmull-Rom through the two keyframes either side of the segment and the
     * two beyond them.
     *
     * <p>Blockbench builds a {@code THREE.SplineCurve} over up to four points and reads the
     * {@code y} at a parameter derived from the segment's alpha. That parameter lands
     * exactly on the segment between the second and third control points, so the result is
     * the standard uniform Catmull-Rom on their values — the control points' <em>times</em>
     * never reach the answer, which is why this reproduces it without the spline object.
     */
    private void catmullRom(int i, float alpha, float[] out) {
        int count = times.length;
        boolean loops = loopWraps && count >= 3;

        /*
         * Existence first, then whether it may be used. A looping clip borrows its missing
         * outer point from the far end of the channel, and a keyframe carrying a
         * discontinuity then suppresses the point on its own side — Blockbench's rule, and
         * a sensible one: a curve should not reach across a deliberate pop for a tangent.
         */
        int beforePlus = i - 1;
        if (beforePlus < 0) {
            beforePlus = loops ? count - 2 : -1;
        }
        if (!hasSingleValue(i)) {
            beforePlus = -1;
        }

        int afterPlus = i + 2;
        if (afterPlus >= count) {
            afterPlus = loops ? 1 : -1;
        }
        if (!hasSingleValue(i + 1)) {
            afterPlus = -1;
        }

        for (int axis = 0; axis < 3; axis++) {
            float p1 = values[i * 6 + 3 + axis];
            float p2 = values[(i + 1) * 6 + axis];
            float p0 = beforePlus >= 0 ? values[beforePlus * 6 + 3 + axis] : p1;
            float p3 = afterPlus >= 0 ? values[afterPlus * 6 + axis] : p2;
            out[axis] = catmullRomAxis(alpha, p0, p1, p2, p3);
        }
    }

    /** Whether this key arrives and leaves with the same value. */
    private boolean hasSingleValue(int key) {
        int at = key * 6;
        return values[at] == values[at + 3]
                && values[at + 1] == values[at + 4]
                && values[at + 2] == values[at + 5];
    }

    /** Three.js's {@code CatmullRom}, at its default tension of a half. */
    private static float catmullRomAxis(float t, float p0, float p1, float p2, float p3) {
        float v0 = (p2 - p0) * 0.5f;
        float v1 = (p3 - p1) * 0.5f;
        float t2 = t * t;
        float t3 = t * t2;
        return (2.0f * p1 - 2.0f * p2 + v0 + v1) * t3
                + (-3.0f * p1 + 3.0f * p2 - 2.0f * v0 - v1) * t2
                + v0 * t
                + p1;
    }

    /**
     * A cubic bezier through the two keyframes' facing handles.
     *
     * <p>The curve is in (time, value) space, so reading a value at a time means inverting
     * it: find the parameter whose time is the one asked for, then evaluate the value
     * there. Blockbench samples the curve two hundred times and lerps between the two
     * nearest; bisection reaches the same curve exactly, in fewer operations.
     *
     * <p>Bisection rather than Newton because the handles are clamped so both control
     * points' times lie inside the segment, which makes the time curve monotonic and
     * bisection unconditionally convergent. Newton is faster when it works, and this is not
     * hot enough to want the failure mode.
     */
    private void bezier(int i, float time, float[] out) {
        float t0 = times[i];
        float t3 = times[i + 1];
        float span = t3 - t0;

        int left = i * 12;
        int right = (i + 1) * 12;

        for (int axis = 0; axis < 3; axis++) {
            float v0 = values[i * 6 + 3 + axis];
            float v3 = values[(i + 1) * 6 + axis];

            float rightTime = handles != null ? handles[left + 6 + axis] : 0.0f;
            float rightValue = handles != null ? handles[left + 9 + axis] : 0.0f;
            float leftTime = handles != null ? handles[right + axis] : 0.0f;
            float leftValue = handles != null ? handles[right + 3 + axis] : 0.0f;

            float t1 = t0 + clamp(rightTime, 0.0f, span);
            float t2 = t3 + clamp(leftTime, -span, 0.0f);
            float v1 = v0 + rightValue;
            float v2 = v3 + leftValue;

            float u = solveForTime(time, t0, t1, t2, t3);
            out[axis] = cubic(u, v0, v1, v2, v3);
        }
    }

    /** Inverts the time curve: the parameter at which the segment reaches {@code time}. */
    private static float solveForTime(float time, float t0, float t1, float t2, float t3) {
        float low = 0.0f;
        float high = 1.0f;
        for (int step = 0; step < BEZIER_ITERATIONS; step++) {
            float mid = (low + high) * 0.5f;
            if (cubic(mid, t0, t1, t2, t3) < time) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return (low + high) * 0.5f;
    }

    private static float cubic(float t, float a, float b, float c, float d) {
        float inv = 1.0f - t;
        return inv * inv * inv * a
                + 3.0f * inv * inv * t * b
                + 3.0f * inv * t * t * c
                + t * t * t * d;
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : Math.min(value, max);
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** The bone this drives, or {@code -1} when the skeleton has no such bone. */
    public int bone() {
        return bone;
    }

    /** The name it was authored against, for a message when it binds to nothing. */
    public String targetName() {
        return targetName;
    }

    /** The offset into a pose's buffer this channel's values are written at. */
    public int poseOffset() {
        return poseOffset;
    }

    /** Which transform this drives. */
    public Property property() {
        return property;
    }

    /** How many keyframes it holds. */
    public int keyCount() {
        return times.length;
    }

    /** Whether every keyframe shares one interpolation mode. */
    public boolean isUniform() {
        return uniform;
    }
}
