package engine.strata.client.render.entity.format;

import engine.strata.client.render.entity.format.RawAnimation.Interpolation;
import engine.strata.client.render.entity.format.RawAnimation.LoopMode;
import engine.strata.client.render.entity.format.RawAnimation.Property;
import engine.strata.client.render.entity.format.RawAnimation.RawBezier;
import engine.strata.client.render.entity.format.RawAnimation.RawChannel;
import engine.strata.client.render.entity.format.RawAnimation.RawClip;
import engine.strata.client.render.entity.format.RawAnimation.RawEvent;
import engine.strata.client.render.entity.format.RawAnimation.RawKey;
import engine.strata.api.version.Compatibility;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3f;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

// ===============================================================
// StrAnimReader
// ===============================================================

/**
 * Reads a {@code .stranim} file into a {@link RawAnimation}.
 *
 * <p>Little-endian binary behind a four-byte {@code STAN} magic, sharing the
 * string-table convention of {@code .strentity} so that {@link BinaryInput}
 * reads both:
 *
 * <pre>
 *   [HEADER 32 bytes]
 *   [STRING TABLE]      uint16-length-prefixed UTF-8, indexed everywhere else
 *   [CLIPS]             each a name, a duration, a loop mode, channels and events
 * </pre>
 *
 * <h2>One version so far</h2>
 *
 * <ul>
 *   <li><b>1</b> &mdash; the original. Four interpolation modes, per-keyframe
 *       interpolation, optional bezier handles, an optional second value per
 *       keyframe, and an event section that is reserved but never written.</li>
 * </ul>
 *
 * <p>Declared by {@link AssetVersion#ENTITY_ANIMATION}, which is what says how far
 * back this build reads and what a mismatch should tell somebody to do about it.
 * The version line is the clip format's own and moves independently of
 * {@code .strentity}'s. Geometry and animation change for unrelated reasons, and
 * re-exporting a model to fix a UV has no business invalidating the clips
 * authored against it. What couples the two is the skeleton fingerprint, which
 * couples them by shape rather than by version number.
 *
 * <h2>What this does not do</h2>
 *
 * <p>It does not resolve a channel to a bone, convert a unit, or order anything.
 * A channel's target is still a name, angles are still degrees, positions are
 * still model units and scale is still an absolute factor. That is the bake's
 * work, and a parse that did any of it could not be checked against the file
 * format alone.
 */
public final class StrAnimReader {

    private static final Logger LOG = CoreLogger.get(StrAnimReader.class);

    /** The magic every clip file opens with. */
    private static final String MAGIC = "STAN";

    /** The header is this wide; the tail is reserved for whatever version 2 needs. */
    private static final int HEADER_BYTES = 32;

    /** Bytes of the header after the last live field. */
    private static final int RESERVED_V1 = 12;

    /**
     * The smallest a clip record can be: a name index, a duration, a loop mode
     * and two counts. Used to reject a clip count that could not fit in the bytes
     * that remain, before any of them are allocated.
     */
    private static final int MIN_CLIP_BYTES = 11;

    /** A channel record's fixed head: target, kind, property, interpolation, count. */
    private static final int MIN_CHANNEL_BYTES = 7;

    /** A keyframe's fixed part: a time, two mode bytes and three floats. */
    private static final int MIN_KEY_BYTES = 18;

    /** An event record, which is fixed width. */
    private static final int EVENT_BYTES = 9;

    private StrAnimReader() {
    }

    // ===============================================================
    // Entry points
    // ===============================================================

    /**
     * Reads clips from a stream, closing it.
     *
     * @param stream the file's bytes.
     * @param source the file's name or path, quoted in any error.
     * @return the parsed clips.
     * @throws EntityModelFormatException if the bytes are not readable clips.
     */
    public static RawAnimation read(InputStream stream, String source) {
        byte[] bytes;
        try (InputStream in = stream) {
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new EntityModelFormatException(
                    "\"" + source + "\" could not be read from disk", e);
        }
        return read(bytes, source);
    }

    /**
     * Reads clips from bytes already in memory.
     *
     * @param bytes  the complete file contents.
     * @param source the file's name or path, quoted in any error.
     * @return the parsed clips.
     * @throws EntityModelFormatException if the bytes are not readable clips.
     */
    public static RawAnimation read(byte[] bytes, String source) {
        if (bytes == null || bytes.length == 0) {
            throw new EntityModelFormatException("\"" + source + "\" is empty");
        }

        BinaryInput in = new BinaryInput(bytes, source);
        RawAnimation animation = parse(in, source);

        LOG.debug("Read {} (v{}): {} clip(s), fingerprint {}",
                source, animation.version(), animation.clips().size(),
                fingerprintText(animation.skeletonFingerprint()));
        return animation;
    }

    // ===============================================================
    // Header
    // ===============================================================

    private static RawAnimation parse(BinaryInput in, String source) {
        String magic = in.fixedString(4, "magic");
        if (!MAGIC.equals(magic)) {
            throw in.fail("opens with \"" + magic + "\" rather than \"" + MAGIC
                    + "\"; it is not a Strata animation file");
        }

        int version = in.u16("version");
        Compatibility verdict = AssetVersion.ENTITY_ANIMATION.check(version);
        if (!verdict.isReadable()) {
            throw in.fail(AssetVersion.ENTITY_ANIMATION.explain(version, verdict));
        }

        int flags = in.u16("flags");
        int stringCount = in.u16("string count");
        int stringTableSize = in.u32("string table size");
        int clipCount = in.u16("clip count");
        int fingerprint = in.bits32("skeleton fingerprint");
        in.skip(RESERVED_V1, "reserved header bytes");

        /*
         * The declared table size is checked against what is left before a single
         * string is read. The count is checked again inside readStringTable; this one
         * catches a header that claims a table larger than the whole file, which is the
         * cheapest possible rejection of a truncated download.
         */
        if (stringTableSize > in.remaining()) {
            throw in.fail("declares a " + stringTableSize + "-byte string table with only "
                    + in.remaining() + " bytes left after its " + HEADER_BYTES
                    + "-byte header; the file is truncated");
        }

        List<String> strings = readStringTable(in, stringCount);

        in.plausibleCount(clipCount, MIN_CLIP_BYTES, "clips");
        List<RawClip> clips = new ArrayList<>(clipCount);
        for (int i = 0; i < clipCount; i++) {
            clips.add(readClip(in, strings, i, version));
        }

        return new RawAnimation(version, flags, fingerprint, List.copyOf(strings),
                List.copyOf(clips));
    }

    private static List<String> readStringTable(BinaryInput in, int count) {
        in.plausibleCount(count, 2, "strings");
        List<String> strings = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            strings.add(in.string("string " + i));
        }
        return strings;
    }

    /**
     * Resolves a string-table index, failing rather than substituting.
     *
     * <p>An index past the table means the file's own cross-references are
     * inconsistent. A placeholder would carry that forward into a clip that binds
     * to a bone named {@code "?"}, finds nothing, and animates nothing, with no
     * line anywhere saying why.
     */
    private static String resolve(BinaryInput in, List<String> strings, int index, String what) {
        if (index < 0 || index >= strings.size()) {
            throw in.fail("names " + what + " with string index " + index
                    + ", but the string table holds " + strings.size() + " entries");
        }
        return strings.get(index);
    }

    // ===============================================================
    // Clips
    // ===============================================================

    private static RawClip readClip(BinaryInput in, List<String> strings, int index,
                                    int version) {
        String name = resolve(in, strings, in.u16("clip " + index + " name"),
                "clip " + index);
        float duration = in.f32("clip \"" + name + "\" duration");
        LoopMode loop = LoopMode.fromWire(in.u8("clip \"" + name + "\" loop mode"));

        int channelCount = in.plausibleCount(
                in.u16("clip \"" + name + "\" channel count"),
                MIN_CHANNEL_BYTES, "channels of clip \"" + name + "\"");
        int eventCount = in.u16("clip \"" + name + "\" event count");

        List<RawChannel> channels = new ArrayList<>(channelCount);
        for (int c = 0; c < channelCount; c++) {
            channels.add(readChannel(in, strings, name, c, version));
        }

        in.plausibleCount(eventCount, EVENT_BYTES, "events of clip \"" + name + "\"");
        List<RawEvent> events = new ArrayList<>(eventCount);
        for (int e = 0; e < eventCount; e++) {
            events.add(readEvent(in, strings, name));
        }

        return new RawClip(name, duration, loop, List.copyOf(channels), List.copyOf(events));
    }

    private static RawChannel readChannel(
            BinaryInput in, List<String> strings, String clip, int index, int version) {

        String where = "channel " + index + " of clip \"" + clip + "\"";

        String target = resolve(in, strings, in.u16(where + " target"), where);
        int targetKind = in.u8(where + " target kind");

        Property property;
        Interpolation interpolation;
        try {
            property = Property.fromWire(in.u8(where + " property"));
            interpolation = Interpolation.fromWire(in.u8(where + " interpolation"));
        } catch (IllegalArgumentException e) {
            /*
             * Translated rather than propagated, because an IllegalArgumentException
             * saying "no property has wire code 7" names neither the file nor the
             * channel, and this is exactly the shape of failure a mismatched exporter
             * produces.
             */
            throw in.fail("has " + where + " with an unreadable value: " + e.getMessage());
        }

        int keyCount = in.plausibleCount(
                in.u16(where + " keyframe count"), MIN_KEY_BYTES, "keyframes of " + where);

        List<RawKey> keys = new ArrayList<>(keyCount);
        for (int k = 0; k < keyCount; k++) {
            keys.add(readKey(in, where, k, version));
        }

        return new RawChannel(target, targetKind, property, interpolation, List.copyOf(keys));
    }

    private static RawKey readKey(BinaryInput in, String where, int index, int version) {
        String what = "keyframe " + index + " of " + where;

        float time = in.f32(what + " time");

        Interpolation interpolation;
        try {
            interpolation = Interpolation.fromWire(in.u8(what + " interpolation"));
        } catch (IllegalArgumentException e) {
            throw in.fail("has " + what + " with an unreadable interpolation: " + e.getMessage());
        }
        if (interpolation == null) {
            throw in.fail("has " + what + " declaring the mixed-interpolation sentinel, which"
                    + " is only meaningful on a channel; a keyframe has exactly one mode");
        }

        int flags = in.u8(what + " flags");
        Vec3f value = in.vec3(what + " value");

        Vec3f post = (flags & KEY_FLAG_HAS_POST) != 0 ? in.vec3(what + " outgoing value") : null;

        /*
         * Version 2 could put an easing here. Version 3 removed it, and these bytes are
         * skipped rather than parsed so a file that carries them still loads. In practice
         * none does - Blockbench has no per-keyframe easing, so nothing could ever author
         * one - but the alternative to skipping is reading a curve's bytes as the next
         * keyframe, which corrupts the rest of the channel silently.
         */
        if (version == VERSION_WITH_EASING && (flags & KEY_FLAG_EASING) != 0) {
            in.u8(what + " easing, which this build no longer reads");
            if ((flags & KEY_FLAG_EASING_ARG) != 0) {
                in.f32(what + " easing argument, which this build no longer reads");
            }
        }

        RawBezier bezier = null;
        if (interpolation == Interpolation.BEZIER) {
            bezier = new RawBezier(
                    in.vec3(what + " left handle time"),
                    in.vec3(what + " left handle value"),
                    in.vec3(what + " right handle time"),
                    in.vec3(what + " right handle value"));
        }

        return new RawKey(time, interpolation, value, post, bezier);
    }

    private static RawEvent readEvent(BinaryInput in, List<String> strings, String clip) {
        String where = "an event of clip \"" + clip + "\"";
        float time = in.f32(where + " time");
        String kind = resolve(in, strings, in.u16(where + " kind"), where);
        String payload = resolve(in, strings, in.u16(where + " payload"), where);
        int authority = in.u8(where + " authority");
        return new RawEvent(time, kind, payload, authority);
    }

    // ===============================================================
    // Shared vocabulary
    // ===============================================================

    /** Set on a keyframe carrying a second, differing outgoing value. */
    static final int KEY_FLAG_HAS_POST = 1;

    /** Version 2's easing bit. Unwritten and unread now; only skipped over. */
    static final int KEY_FLAG_EASING = 2;

    /** Version 2's easing-argument bit, which only ever appeared beside the one above. */
    static final int KEY_FLAG_EASING_ARG = 4;

    /** The one version whose keyframes could carry an easing. */
    private static final int VERSION_WITH_EASING = 2;

    /**
     * Renders a fingerprint the way the exporter logs it, so the two can be
     * compared by eye when a clip is refused.
     *
     * @param fingerprint the hash.
     * @return it, as eight lower-case hexadecimal digits behind {@code 0x}.
     */
    public static String fingerprintText(int fingerprint) {
        return "0x" + String.format("%08x", fingerprint);
    }
}
