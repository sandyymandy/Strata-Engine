package engine.strata.client.render.entity.format;

import engine.strata.common.util.Vec3f;

import java.util.List;

// ===============================================================
// RawAnimation
// ===============================================================

/**
 * A faithful image of one {@code .stranim} file, in the file's own shape.
 *
 * <p>Like {@link RawModel}, this interprets nothing. Angles are still degrees,
 * positions are still model units, scale is still an absolute factor, channels
 * still name their bone by string, and the keyframes are in the order they were
 * written. Turning that into something samplable is the bake's job, and keeping
 * the two apart means a parsing bug and a baking bug never look like each other.
 *
 * <p>Short-lived by design: one exists between the reader and the bake and is
 * discarded once the clips are built.
 *
 * @param version             the binary version from the header.
 * @param flags               header flags; none are defined yet.
 * @param skeletonFingerprint a hash over the ordered bone names of the model these
 *                            clips were authored against. Checked at bind, so that
 *                            a clip meeting a skeleton it was not written for is
 *                            refused rather than left rotating the wrong limbs.
 * @param strings             the file's string table, in order.
 * @param clips               every clip in the file.
 */
public record RawAnimation(
        int version,
        int flags,
        int skeletonFingerprint,
        List<String> strings,
        List<RawClip> clips) {

    // ===============================================================
    // Vocabulary
    // ===============================================================

    /**
     * What a clip does when the playhead runs off its end.
     *
     * <p>Blockbench's three and no more, because the timeline offers no others
     * and inventing a fourth here would be a mode no exporter could ever write.
     */
    public enum LoopMode {

        /** Stop at the end and stop contributing. */
        ONCE,

        /** Wrap back to the start and keep going. */
        LOOP,

        /** Stop at the end and hold the final pose. */
        HOLD;

        /**
         * @param code the wire byte.
         * @return the mode it names, or {@link #ONCE} for a byte this build does
         *         not know &mdash; an unplayable clip is worse than one that
         *         stops early.
         */
        public static LoopMode fromWire(int code) {
            LoopMode[] modes = values();
            return code >= 0 && code < modes.length ? modes[code] : ONCE;
        }
    }

    /**
     * Which of a bone's three transforms a channel drives.
     *
     * <p>Ordered to match the wire codes the exporter writes, which in turn match
     * the order Blockbench lists its transform channels.
     */
    public enum Property {

        /** Euler degrees, added to the bone's authored rest rotation. */
        ROTATION,

        /** Model units, added to the bone's authored pivot in its parent's space. */
        POSITION,

        /** An absolute factor, where one leaves the bone at its authored size. */
        SCALE;

        /**
         * @param code the wire byte.
         * @return the property it names.
         * @throws IllegalArgumentException if the byte names none.
         */
        public static Property fromWire(int code) {
            Property[] properties = values();
            if (code < 0 || code >= properties.length) {
                throw new IllegalArgumentException("no property has wire code " + code);
            }
            return properties[code];
        }
    }

    /**
     * How the sampler gets from one keyframe to the next.
     *
     * <p>All four of Blockbench's, bezier included. Each axis is interpolated
     * independently, because that is how the file is authored: a bezier keyframe
     * carries a separate pair of handles per axis, which makes a rotation channel
     * three scalar curves rather than a sequence of orientations.
     */
    public enum Interpolation {

        /** Hold the previous value until the next keyframe is reached. */
        STEP,

        /** Straight line between the two values. */
        LINEAR,

        /** A Catmull-Rom spline through the surrounding keyframes. */
        CATMULLROM,

        /** A cubic bezier, shaped by the handles the two keyframes carry. */
        BEZIER;

        /** Written as a channel's mode when its keyframes do not agree on one. */
        public static final int WIRE_MIXED = 255;

        /**
         * @param code the wire byte.
         * @return the mode it names, or {@code null} for {@link #WIRE_MIXED}.
         * @throws IllegalArgumentException if the byte names neither.
         */
        public static Interpolation fromWire(int code) {
            if (code == WIRE_MIXED) {
                return null;
            }
            Interpolation[] modes = values();
            if (code < 0 || code >= modes.length) {
                throw new IllegalArgumentException("no interpolation has wire code " + code);
            }
            return modes[code];
        }
    }

    // ===============================================================
    // The file's contents
    // ===============================================================

    /**
     * One named animation.
     *
     * @param name     the clip's name, as authored.
     * @param duration how long it runs, in seconds.
     * @param loop     what happens at the end.
     * @param channels one per bone per property that carries keyframes.
     * @param events   points on the timeline. Always empty at version 1: the
     *                 section's layout is reserved but nothing writes it, because
     *                 what an authority byte means is settled by &sect;9 and
     *                 guessing it would bake the guess into every exported file.
     */
    public record RawClip(
            String name,
            float duration,
            LoopMode loop,
            List<RawChannel> channels,
            List<RawEvent> events) {
    }

    /**
     * One property of one bone, over time.
     *
     * @param targetName    the bone's name. A name rather than an index, because a
     *                      model gains and loses bones during authoring and an
     *                      index-keyed clip silently retargets the moment somebody
     *                      inserts one.
     * @param targetKind    {@code 0} for a group bone, {@code 1} for an armature
     *                      bone. Both hierarchies may hold the same name, so a
     *                      channel that did not say which it meant would bind to
     *                      whichever was indexed first.
     * @param property      which transform this drives.
     * @param interpolation the mode every keyframe shares, or {@code null} when
     *                      they differ. A hint only &mdash; the authority is the
     *                      mode on each keyframe.
     * @param keys          the keyframes, ordered by time.
     */
    public record RawChannel(
            String targetName,
            int targetKind,
            Property property,
            Interpolation interpolation,
            List<RawKey> keys) {
    }

    /**
     * One keyframe.
     *
     * @param time          when it happens, in seconds from the clip's start.
     * @param interpolation how to get from here to the next one.
     * @param value         the value approached from the left.
     * @param post          the value leaving to the right, or {@code null} when it
     *                      is the same. Two differing values at one instant are how
     *                      Blockbench authors an instant pop without splitting the
     *                      channel, and dropping the second would silently delete it.
     * @param bezier        the handles, or {@code null} when this keyframe has none.
     */
    public record RawKey(
            float time,
            Interpolation interpolation,
            Vec3f value,
            Vec3f post,
            RawBezier bezier) {

        /** @return the value this keyframe leaves with, which is usually the one it arrived at. */
        public Vec3f outgoing() {
            return post != null ? post : value;
        }
    }

    /**
     * A bezier keyframe's four handles, each a component per axis.
     *
     * <p>Per axis, and that is the whole reason rotation stays Euler through the
     * sampler: three axes with three independent tangents are not an orientation
     * that could be slerped.
     *
     * @param leftTime   incoming handle time offsets, relative to the keyframe.
     * @param leftValue  incoming handle value offsets, relative to the keyframe.
     * @param rightTime  outgoing handle time offsets.
     * @param rightValue outgoing handle value offsets.
     */
    public record RawBezier(
            Vec3f leftTime,
            Vec3f leftValue,
            Vec3f rightTime,
            Vec3f rightValue) {
    }

    /**
     * A point on the timeline that something should happen at.
     *
     * @param time      when, in seconds from the clip's start.
     * @param kind      what kind of event it is.
     * @param payload   its argument, if it has one.
     * @param authority who decides it happened. &sect;9.
     */
    public record RawEvent(
            float time,
            String kind,
            String payload,
            int authority) {
    }
}
