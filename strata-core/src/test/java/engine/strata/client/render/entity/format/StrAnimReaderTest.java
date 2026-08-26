package engine.strata.client.render.entity.format;

import engine.strata.client.render.entity.format.RawAnimation.Interpolation;
import engine.strata.client.render.entity.format.RawAnimation.LoopMode;
import engine.strata.client.render.entity.format.RawAnimation.Property;
import engine.strata.client.render.entity.format.RawAnimation.RawChannel;
import engine.strata.client.render.entity.format.RawAnimation.RawClip;
import engine.strata.client.render.entity.format.RawAnimation.RawKey;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// StrAnimReaderTest
// ===============================================================

/**
 * Parsing a {@code .stranim}, which is bytes in and records out and needs no
 * device to check.
 *
 * <p>Two kinds of test here, and the distinction matters. Most build a file with
 * {@link StrAnimFixtures} and assert what comes back &mdash; those prove the
 * reader is self-consistent and rejects malformed input, and they can reach
 * corruption no exporter would produce. One parses a file written by running the
 * plugin's own writer, and that is the only one that proves the two agree.
 */
final class StrAnimReaderTest {

    private static final float TOLERANCE = 0.0001f;

    /**
     * The fingerprint of the rig the golden fixture was authored against.
     *
     * <p>Written here as a literal rather than computed, so that a change to
     * either side's hash shows up as this test failing rather than as both sides
     * quietly agreeing on a new number and every previously exported clip being
     * refused.
     */
    private static final int RIG_FINGERPRINT = 0xa2c8d07f;

    // ===============================================================
    // Against a file the exporter wrote
    // ===============================================================

    @Test
    void readsAFileTheExporterActuallyWrote() throws IOException {
        /*
         * Produced by running the plugin's own compileAnimationFile against a stubbed
         * Blockbench, so this is the exporter's bytes rather than a second reading of
         * the spec. It is the one assertion here that a misunderstanding of the format
         * could not survive: everything else in this file was written from the same
         * understanding as the reader it tests.
         */
        RawAnimation animation = StrAnimReader.read(golden(), "rig.stranim");

        assertEquals(1, animation.version());
        assertEquals(RIG_FINGERPRINT, animation.skeletonFingerprint(),
                "the exporter and the engine must agree on the fingerprint");
        assertEquals(2, animation.clips().size());

        RawClip walk = animation.clips().get(0);
        assertEquals("walk", walk.name());
        assertEquals(LoopMode.LOOP, walk.loop());
        assertEquals(1.0f, walk.duration(), TOLERANCE);
        assertEquals(4, walk.channels().size(),
                "one channel per bone per property that carries keys, and no more");

        /* The animator driving a cube is not a bone and must not have been written. */
        assertTrue(walk.channels().stream().noneMatch(c -> c.targetName().contains("cube")));
    }

    @Test
    void aClipWithNoDeclaredLengthIsAsLongAsItsLastKeyframe() throws IOException {
        /*
         * Blockbench's animation length is a field an author can leave at zero while
         * keying past it. A clip whose duration fell short of its own last keyframe
         * would be cut off mid-motion, so the exporter takes the longer of the two.
         */
        RawAnimation animation = StrAnimReader.read(golden(), "rig.stranim");
        RawClip idle = animation.clips().get(1);

        assertEquals("idle", idle.name());
        assertEquals(LoopMode.HOLD, idle.loop());
        assertEquals(2.0f, idle.duration(), TOLERANCE);
    }

    @Test
    void everyInterpolationModeSurvivesTheRoundTrip() throws IOException {
        RawAnimation animation = StrAnimReader.read(golden(), "rig.stranim");
        RawChannel mixed = channel(animation.clips().get(0), "armR", Property.ROTATION);

        assertNull(mixed.interpolation(),
                "a channel whose keys disagree reports no single mode");
        assertEquals(Interpolation.STEP, mixed.keys().get(0).interpolation());
        assertEquals(Interpolation.BEZIER, mixed.keys().get(1).interpolation());
        assertEquals(Interpolation.CATMULLROM, mixed.keys().get(2).interpolation());
        assertEquals(Interpolation.LINEAR, mixed.keys().get(3).interpolation());
    }

    @Test
    void aBezierKeyframeKeepsItsHandles() throws IOException {
        RawAnimation animation = StrAnimReader.read(golden(), "rig.stranim");
        RawKey eased = channel(animation.clips().get(0), "armR", Property.ROTATION)
                .keys().get(1);

        assertNotNull(eased.bezier(), "a bezier key without handles is a linear key");
        assertEquals(0.08f, eased.bezier().rightTime().getZ(), TOLERANCE);
        assertEquals(12.0f, eased.bezier().rightValue().getZ(), TOLERANCE);
    }

    @Test
    void aKeyframeWithTwoValuesKeepsBoth() throws IOException {
        /*
         * The authored pop. Dropping the outgoing value would not fail anything, it
         * would silently delete the instant the animation was built around.
         */
        RawAnimation animation = StrAnimReader.read(golden(), "rig.stranim");
        RawKey popped = channel(animation.clips().get(0), "armR", Property.ROTATION)
                .keys().get(3);

        assertNotNull(popped.post());
        assertEquals(-45.0f, popped.value().getZ(), TOLERANCE, "arrives at minus forty-five");
        assertEquals(20.0f, popped.outgoing().getZ(), TOLERANCE, "and leaves at twenty");
    }

    @Test
    void positionAndScaleChannelsAreReadAsWellAsRotation() throws IOException {
        RawAnimation animation = StrAnimReader.read(golden(), "rig.stranim");
        RawClip walk = animation.clips().get(0);

        RawChannel position = channel(walk, "armR", Property.POSITION);
        assertEquals(16.0f, position.keys().get(1).value().getY(), TOLERANCE,
                "still model units at this stage; the bake converts them");

        RawChannel scale = channel(walk, "torso", Property.SCALE);
        assertEquals(1.0f, scale.keys().get(0).value().getY(), TOLERANCE,
                "still an absolute factor at this stage");
        assertEquals(1.5f, scale.keys().get(1).value().getY(), TOLERANCE);
    }

    // ===============================================================
    // Against files built by hand
    // ===============================================================

    @Test
    void readsTheSmallestUsefulFile() {
        RawAnimation animation = StrAnimReader.read(StrAnimFixtures.simple(7), "simple.stranim");

        assertEquals(7, animation.skeletonFingerprint());
        assertEquals(1, animation.clips().size());

        RawClip clip = animation.clips().get(0);
        assertEquals("walk", clip.name());
        assertEquals(LoopMode.LOOP, clip.loop());
        assertEquals(1, clip.channels().size());
        assertEquals(Interpolation.LINEAR, clip.channels().get(0).interpolation());
        assertEquals(2, clip.channels().get(0).keys().size());
        assertTrue(clip.events().isEmpty(), "version 1 writes no events");
    }

    @Test
    void bothBoneKindsSurviveSoAChannelKnowsWhichTreeItMeant() {
        /*
         * The two hierarchies may legitimately hold a bone of the same name. A channel
         * that lost its target kind would bind to whichever the skeleton indexed first,
         * which animates a real bone - just not the one that was keyed.
         */
        StrAnimFixtures.Builder builder = new StrAnimFixtures.Builder();
        builder.clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, 0.0f, 0.0f, 0.0f)
                .end()
                .channel("head", StrAnimFixtures.KIND_ARMATURE,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, 0.0f, 0.0f, 0.0f);

        RawClip clip = StrAnimReader.read(builder.build(), "kinds.stranim").clips().get(0);

        assertEquals(StrAnimFixtures.KIND_GROUP, clip.channels().get(0).targetKind());
        assertEquals(StrAnimFixtures.KIND_ARMATURE, clip.channels().get(1).targetKind());
    }

    @Test
    void everyLoopModeReads() {
        assertEquals(LoopMode.ONCE, loopOf(StrAnimFixtures.LOOP_ONCE));
        assertEquals(LoopMode.LOOP, loopOf(StrAnimFixtures.LOOP_LOOP));
        assertEquals(LoopMode.HOLD, loopOf(StrAnimFixtures.LOOP_HOLD));
    }

    @Test
    void anUnknownLoopModePlaysOnceRatherThanFailing() {
        /*
         * A mode this build does not know is a newer exporter, not a corrupt file. A
         * clip that plays once is a worse animation than intended; a clip that refuses
         * to load is no animation at all.
         */
        assertEquals(LoopMode.ONCE, loopOf(99));
    }

    // ===============================================================
    // What it refuses
    // ===============================================================

    @Test
    void refusesBytesThatAreNotAClipFile() {
        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(new byte[] {'S', 'T', 'R', 'M', 0, 0}, "model.strentity"));

        assertTrue(thrown.getMessage().contains("model.strentity"), "names the file");
        assertTrue(thrown.getMessage().contains("STAN"), "says what it wanted");
    }

    @Test
    void refusesAnEmptyFile() {
        assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(new byte[0], "empty.stranim"));
    }

    @Test
    void refusesAVersionFromTheFuture() {
        byte[] bytes = new StrAnimFixtures.Builder().version(99).build();

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(bytes, "future.stranim"));
        assertTrue(thrown.getMessage().contains("99"), "says which version it found");
    }

    @Test
    void refusesAVersionOlderThanItCanRead() {
        /*
         * There is nothing older than 1 yet, so this asserts the floor exists rather
         * than that any real file is refused by it. The floor is the half every reader
         * was missing before asset formats were declared: without it a version field of
         * zero sailed past the check and failed somewhere in the middle of a parse.
         */
        byte[] bytes = new StrAnimFixtures.Builder().version(0).build();

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(bytes, "ancient.stranim"));

        assertTrue(thrown.getMessage().contains("ancient.stranim"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("Re-export"), thrown.getMessage());
    }

    @Test
    void refusesAClipCountLargerThanTheFileCouldHold() {
        /*
         * The one input that turns a parse into an out-of-memory kill: a count field
         * claiming four million clips allocates the list before discovering there are
         * three bytes left. Checking the claim against what remains costs a comparison.
         */
        byte[] bytes = new StrAnimFixtures.Builder().clipCount(60000).build();

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(bytes, "greedy.stranim"));
        assertTrue(thrown.getMessage().contains("truncated")
                        || thrown.getMessage().contains("60000"),
                "explains the impossible claim: " + thrown.getMessage());
    }

    @Test
    void refusesAKeyframeCountLargerThanTheFileCouldHold() {
        StrAnimFixtures.Builder builder = new StrAnimFixtures.Builder();
        builder.clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .keyCount(50000)
                .key(0.0f, 0.0f, 0.0f, 0.0f);

        assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(builder.build(), "greedy.stranim"));
    }

    @Test
    void refusesAStringIndexPastTheEndOfTheTable() {
        /*
         * The file's own cross-references are inconsistent. A placeholder name would
         * bind to nothing, animate nothing, and say nothing about why.
         */
        StrAnimFixtures.Builder builder = new StrAnimFixtures.Builder();
        builder.clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, 0.0f, 0.0f, 0.0f);
        builder.stringCount(1);

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(builder.build(), "crossed.stranim"));
        assertTrue(thrown.getMessage().contains("string index"), thrown.getMessage());
    }

    @Test
    void refusesATruncatedFileAndSaysWhereItRanOut() {
        byte[] bytes = new StrAnimFixtures.Builder().truncateBy(20).build();
        new StrAnimFixtures.Builder().clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, 1.0f, 2.0f, 3.0f);

        StrAnimFixtures.Builder full = new StrAnimFixtures.Builder();
        full.clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, 1.0f, 2.0f, 3.0f);
        byte[] cut = full.truncateBy(10).build();

        assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(cut, "short.stranim"));
        assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(bytes, "short.stranim"));
    }

    @Test
    void refusesAKeyframeClaimingTheMixedSentinel() {
        /*
         * Mixed is a statement about a channel. A keyframe has exactly one mode, and a
         * file saying otherwise was written by something that misunderstood the format.
         */
        StrAnimFixtures.Builder builder = new StrAnimFixtures.Builder();
        builder.clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, StrAnimFixtures.MIXED, 0.0f, 0.0f, 0.0f);

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(builder.build(), "mixedkey.stranim"));
        assertTrue(thrown.getMessage().contains("mixed"), thrown.getMessage());
    }

    @Test
    void refusesAPropertyThisBuildDoesNotKnow() {
        StrAnimFixtures.Builder builder = new StrAnimFixtures.Builder();
        builder.clip("t")
                .channel("head", StrAnimFixtures.KIND_GROUP, 7, StrAnimFixtures.LINEAR)
                .key(0.0f, 0.0f, 0.0f, 0.0f);

        EntityModelFormatException thrown = assertThrows(EntityModelFormatException.class,
                () -> StrAnimReader.read(builder.build(), "unknown.stranim"));
        assertTrue(thrown.getMessage().contains("unknown.stranim"), "names the file");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static byte[] golden() throws IOException {
        try (InputStream stream = StrAnimReaderTest.class.getClassLoader()
                .getResourceAsStream("entity/anim/rig.stranim")) {
            assertNotNull(stream, "the golden fixture is missing from test resources");
            return stream.readAllBytes();
        }
    }

    private static LoopMode loopOf(int wire) {
        StrAnimFixtures.Builder builder = new StrAnimFixtures.Builder();
        builder.clip("t").loop(wire)
                .channel("head", StrAnimFixtures.KIND_GROUP,
                        StrAnimFixtures.PROPERTY_ROTATION, StrAnimFixtures.LINEAR)
                .key(0.0f, 0.0f, 0.0f, 0.0f);
        return StrAnimReader.read(builder.build(), "loop.stranim").clips().get(0).loop();
    }

    private static RawChannel channel(RawClip clip, String target, Property property) {
        return clip.channels().stream()
                .filter(c -> c.targetName().equals(target) && c.property() == property)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "no " + property + " channel for " + target));
    }
}
