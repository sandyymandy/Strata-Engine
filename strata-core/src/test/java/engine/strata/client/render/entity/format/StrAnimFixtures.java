package engine.strata.client.render.entity.format;

import engine.strata.client.render.entity.format.StrEntityFixtures.Writer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// StrAnimFixtures
// ===============================================================

/**
 * Builds {@code .stranim} files in memory, so the reader can be tested against
 * shapes no exporter would ever produce.
 *
 * <h2>What this is for, and what it is not</h2>
 *
 * <p>This is a second transcription of the format, written from the spec rather
 * than from the reader. That makes it useful for the cases a real export cannot
 * reach &mdash; a truncated file, a count that claims more keyframes than the
 * file has bytes for, a string index past the end of the table &mdash; and it is
 * the only way to test them, because the plugin will not write a corrupt file on
 * request.
 *
 * <p>It is <em>not</em> what proves the reader agrees with the exporter. Both
 * this and the reader were written from the same understanding of the format, so
 * a misreading would live in both and every assertion would still pass. That
 * question is settled separately, by
 * {@link StrAnimReaderTest#readsAFileTheExporterActuallyWrote}, which parses a
 * file produced by running the plugin's own writer.
 */
final class StrAnimFixtures {

    static final int VERSION = 1;

    /** Wire codes, restated here rather than imported, so a renumbering is caught. */
    static final int LOOP_ONCE = 0;
    static final int LOOP_LOOP = 1;
    static final int LOOP_HOLD = 2;

    static final int KIND_GROUP = 0;
    static final int KIND_ARMATURE = 1;

    static final int PROPERTY_ROTATION = 0;
    static final int PROPERTY_POSITION = 1;
    static final int PROPERTY_SCALE = 2;

    static final int STEP = 0;
    static final int LINEAR = 1;
    static final int CATMULLROM = 2;
    static final int BEZIER = 3;
    static final int MIXED = 255;

    static final int FLAG_HAS_POST = 1;

    private StrAnimFixtures() {
    }

    // ===============================================================
    // Builder
    // ===============================================================

    /**
     * Assembles a clip file one piece at a time, interning strings the way the
     * exporter does so indices line up.
     */
    static final class Builder {

        private final Map<String, Integer> strings = new LinkedHashMap<>();
        private final List<Clip> clips = new ArrayList<>();

        private int version = VERSION;
        private int fingerprint;

        /** Overrides written into the header to make a corrupt file on purpose. */
        private Integer forcedClipCount;
        private Integer forcedStringCount;
        private Integer forcedStringTableSize;
        private int truncateBy;

        int intern(String value) {
            return strings.computeIfAbsent(value, key -> strings.size());
        }

        Builder version(int version) {
            this.version = version;
            return this;
        }

        Builder fingerprint(int fingerprint) {
            this.fingerprint = fingerprint;
            return this;
        }

        Builder clipCount(int count) {
            this.forcedClipCount = count;
            return this;
        }

        Builder stringCount(int count) {
            this.forcedStringCount = count;
            return this;
        }

        Builder stringTableSize(int size) {
            this.forcedStringTableSize = size;
            return this;
        }

        Builder truncateBy(int bytes) {
            this.truncateBy = bytes;
            return this;
        }

        Clip clip(String name) {
            Clip clip = new Clip(this, name);
            clips.add(clip);
            return clip;
        }

        byte[] build() {
            Writer body = new Writer();
            for (Clip clip : clips) {
                clip.write(body);
            }

            Writer table = new Writer();
            for (String value : strings.keySet()) {
                table.string(value);
            }
            byte[] tableBytes = table.toBytes();

            Writer out = new Writer();
            out.fixedString("STAN", 4);
            out.u16(version);
            out.u16(0);
            out.u16(forcedStringCount != null ? forcedStringCount : strings.size());
            out.u32(forcedStringTableSize != null ? forcedStringTableSize : tableBytes.length);
            out.u16(forcedClipCount != null ? forcedClipCount : clips.size());
            out.u32(fingerprint);
            for (int i = 0; i < 12; i++) {
                out.u8(0);
            }
            out.raw(tableBytes);
            out.raw(body.toBytes());

            byte[] bytes = out.toBytes();
            if (truncateBy > 0) {
                byte[] cut = new byte[Math.max(0, bytes.length - truncateBy)];
                System.arraycopy(bytes, 0, cut, 0, cut.length);
                return cut;
            }
            return bytes;
        }
    }

    // ===============================================================
    // Clips and channels
    // ===============================================================

    static final class Clip {

        private final Builder owner;
        private final int nameIndex;
        private final List<Channel> channels = new ArrayList<>();

        private float duration = 1.0f;
        private int loop = LOOP_ONCE;
        private Integer forcedChannelCount;
        private int eventCount;

        Clip(Builder owner, String name) {
            this.owner = owner;
            this.nameIndex = owner.intern(name);
        }

        Clip duration(float duration) {
            this.duration = duration;
            return this;
        }

        Clip loop(int loop) {
            this.loop = loop;
            return this;
        }

        Clip channelCount(int count) {
            this.forcedChannelCount = count;
            return this;
        }

        Clip eventCount(int count) {
            this.eventCount = count;
            return this;
        }

        Channel channel(String target, int kind, int property, int interpolation) {
            Channel channel = new Channel(this, owner.intern(target), kind, property,
                    interpolation);
            channels.add(channel);
            return channel;
        }

        Builder end() {
            return owner;
        }

        void write(Writer out) {
            out.u16(nameIndex);
            out.f32(duration);
            out.u8(loop);
            out.u16(forcedChannelCount != null ? forcedChannelCount : channels.size());
            out.u16(eventCount);
            for (Channel channel : channels) {
                channel.write(out);
            }
        }
    }

    static final class Channel {

        private final Clip owner;
        private final int targetIndex;
        private final int kind;
        private final int property;
        private final int interpolation;
        private final List<Key> keys = new ArrayList<>();

        private Integer forcedKeyCount;

        Channel(Clip owner, int targetIndex, int kind, int property, int interpolation) {
            this.owner = owner;
            this.targetIndex = targetIndex;
            this.kind = kind;
            this.property = property;
            this.interpolation = interpolation;
        }

        Channel keyCount(int count) {
            this.forcedKeyCount = count;
            return this;
        }

        Channel key(float time, float x, float y, float z) {
            return key(time, interpolation, x, y, z);
        }

        Channel key(float time, int mode, float x, float y, float z) {
            keys.add(new Key(time, mode, new float[] {x, y, z}, null, null));
            return this;
        }

        /** A keyframe with a second, differing outgoing value: an authored pop. */
        Channel keyWithPost(float time, int mode,
                            float x, float y, float z,
                            float px, float py, float pz) {
            keys.add(new Key(time, mode, new float[] {x, y, z}, new float[] {px, py, pz}, null));
            return this;
        }

        /** A bezier keyframe and its four per-axis handles. */
        Channel bezierKey(float time, float x, float y, float z,
                          float[] leftTime, float[] leftValue,
                          float[] rightTime, float[] rightValue) {
            keys.add(new Key(time, BEZIER, new float[] {x, y, z}, null,
                    new float[][] {leftTime, leftValue, rightTime, rightValue}));
            return this;
        }

        Clip end() {
            return owner;
        }

        void write(Writer out) {
            out.u16(targetIndex);
            out.u8(kind);
            out.u8(property);
            out.u8(interpolation);
            out.u16(forcedKeyCount != null ? forcedKeyCount : keys.size());
            for (Key key : keys) {
                key.write(out);
            }
        }
    }

    private record Key(float time, int mode, float[] value, float[] post, float[][] bezier) {

        void write(Writer out) {
            out.f32(time);
            out.u8(mode);
            out.u8(post != null ? FLAG_HAS_POST : 0);
            out.vec3(value[0], value[1], value[2]);
            if (post != null) {
                out.vec3(post[0], post[1], post[2]);
            }
            if (bezier != null) {
                for (float[] handle : bezier) {
                    out.vec3(handle[0], handle[1], handle[2]);
                }
            }
        }
    }

    // ===============================================================
    // Ready-made files
    // ===============================================================

    /** A one-clip, one-channel file: the smallest thing that plays. */
    static byte[] simple(int fingerprint) {
        Builder builder = new Builder().fingerprint(fingerprint);
        builder.clip("walk").duration(1.0f).loop(LOOP_LOOP)
                .channel("head", KIND_GROUP, PROPERTY_ROTATION, LINEAR)
                .key(0.0f, 0.0f, 0.0f, 0.0f)
                .key(1.0f, 90.0f, 0.0f, 0.0f);
        return builder.build();
    }
}
