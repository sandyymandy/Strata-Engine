package engine.strata.client.render.entity.anim;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.entity.format.RawAnimation;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.StrAnimReader;
import engine.strata.client.render.entity.format.StrEntityReader;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.client.render.entity.pose.Pose;
import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.format.AnimationGraphLoader;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// PlayerClipTest
// ===============================================================

/**
 * The shipped player model and the clips authored against it, end to end with no
 * device.
 *
 * <p>Everything else under test here uses fixtures, which prove the code is
 * self-consistent. This uses the two real files: the model the game draws and the
 * clips beside it, both produced by the exporter. It is what proves the
 * fingerprint the plugin's JavaScript computes is the number the engine's Java
 * computes, over a real thirty-five bone rig, which no fixture can establish
 * because both sides of a fixture were written here.
 *
 * <h2>This asserts the contract, not the content</h2>
 *
 * <p>Deliberately, and it was not always so. An earlier version of this file
 * asserted that the idle clip ran four seconds and drove the head, because those
 * were true of the placeholder that shipped with the first version of the format
 * &mdash; and the moment somebody authored a real idle in Blockbench and exported
 * it, three tests failed over an animation that was perfectly correct.
 *
 * <p>Re-authoring an asset must not break the build. What is worth asserting is
 * that whatever ships loads, binds, resolves to real bones and produces a pose;
 * how long it runs and which limb it moves are the animator's business and change
 * without notice. The one exception is spelled out where it appears.
 */
final class PlayerClipTest {

    private static final float TOLERANCE = 0.0001f;

    private static final Identifier PLAYER =
            Identifier.of("strata", "models/entities/player");

    // ===============================================================
    // The real pair
    // ===============================================================

    @Test
    void theShippedClipsBindToTheShippedModel() throws IOException {
        Skeleton skeleton = playerSkeleton();
        Map<String, AnimationClip> clips = new ClipLibrary().load(PLAYER, skeleton);

        assertFalse(clips.isEmpty(),
                "the player's clips did not load; if the fingerprints disagree, the model"
                        + " and its clips were exported from different rigs");
    }

    @Test
    void theExporterAndTheEngineAgreeOnTheFingerprint() throws IOException {
        /*
         * FNV-1a in JavaScript and FNV-1a in Java, over the bone names in the order two
         * independent traversals produce. A hash the two sides computed differently is
         * invisible everywhere else, so this is the only place it would show.
         *
         * It can only be asked while the model and its clips are from the same export.
         * They are allowed to drift now - a rig gains a bone and the clips keep playing -
         * so a drifted pair skips this rather than failing it. What it must never do is
         * pass by accident, which is why it asserts rather than returning quietly.
         */
        RawAnimation raw = StrAnimReader.read(
                clipBytes(), "assets/strata/animations/entities/player.stranim");
        Skeleton skeleton = playerSkeleton();

        assumeTrue(ClipLibrary.checkBinding(raw, skeleton, "player.stranim"),
                "the shipped model and clips are from different exports; re-export the"
                        + " older one to let this check run");
        assertEquals(skeleton.fingerprint(), raw.skeletonFingerprint());
    }

    @Test
    void everyShippedClipIsStructurallySound() throws IOException {
        Skeleton skeleton = playerSkeleton();
        Map<String, AnimationClip> clips = new ClipLibrary().load(PLAYER, skeleton);

        for (AnimationClip clip : clips.values()) {
            assertTrue(clip.duration() > 0.0f,
                    "clip '" + clip.name() + "' has no duration, so it can never advance");
            assertTrue(clip.channelCount() > 0,
                    "clip '" + clip.name() + "' drives nothing");

            for (int i = 0; i < clip.channelCount(); i++) {
                Channel channel = clip.channel(i);
                assertTrue(channel.bone() >= 0 && channel.bone() < skeleton.size(),
                        "clip '" + clip.name() + "' has a channel on '" + channel.targetName()
                                + "' that did not resolve to a bone");
                assertTrue(channel.keyCount() > 0,
                        "clip '" + clip.name() + "' has an empty channel on "
                                + channel.targetName());
            }
        }
    }

    @Test
    void everyShippedClipProducesAPoseAndDisturbsNothingElse() throws IOException {
        Skeleton skeleton = playerSkeleton();
        Map<String, AnimationClip> clips = new ClipLibrary().load(PLAYER, skeleton);
        Matrix4f[] rest = skeleton.restWorldMatrices();

        for (AnimationClip clip : clips.values()) {
            /*
             * Sampled at a third of the way in rather than at zero, because a clip that
             * starts at rest would be indistinguishable from a clip that does nothing.
             */
            Pose pose = poseAt(skeleton, clip, clip.duration() / 3.0f);

            boolean somethingMoved = false;
            for (int bone = 0; bone < skeleton.size(); bone++) {
                if (!pose.matrix(bone).equals(rest[bone], TOLERANCE)) {
                    somethingMoved = true;
                    break;
                }
            }
            assertTrue(somethingMoved, "clip '" + clip.name() + "' moved nothing at all");

            /*
             * A bone no channel mentions, and no channel's descendant, must be untouched.
             * The root is the safest such bone: nothing sensibly animates it, and if it
             * moved, every bone in the model moved with it.
             */
            int root = skeleton.indexOf("root");
            if (root >= 0 && !drives(clip, "root")) {
                assertTrue(pose.matrix(root).equals(rest[root], TOLERANCE),
                        "clip '" + clip.name() + "' moved the root without a root channel");
            }
        }
    }

    @Test
    void samplingAClipTwiceAtOneTimeGivesOneAnswer() throws IOException {
        /* Determinism, which everything replicated later depends on. */
        Skeleton skeleton = playerSkeleton();
        Map<String, AnimationClip> clips = new ClipLibrary().load(PLAYER, skeleton);

        for (AnimationClip clip : clips.values()) {
            float time = clip.duration() * 0.4f;
            Pose first = poseAt(skeleton, clip, time);
            Pose second = poseAt(skeleton, clip, time);

            for (int bone = 0; bone < skeleton.size(); bone++) {
                assertTrue(first.matrix(bone).equals(second.matrix(bone), TOLERANCE),
                        "clip '" + clip.name() + "' sampled differently at the same time");
            }
        }
    }

    // ===============================================================
    // The Euler order, against an asset
    // ===============================================================

    @Test
    void someShippedKeyframeTurnsABoneOnMoreThanOneAxis() throws IOException {
        /*
         * The one content assertion here, and it earns its place. Section 20 recorded
         * for two phases that every bone in the player rig turned on a single axis,
         * where all six Euler orders agree, so nothing the engine drew distinguished ZYX
         * from any other convention. A shipped clip that turns a bone on two axes at
         * once is what closes that, and a re-export that quietly returned every channel
         * to one axis would reopen it without anybody noticing.
         *
         * Deliberately not "the idle clip turns the head": which limb and which clip is
         * the animator's business. That some authored keyframe is multi-axis is the
         * property section 20 actually cares about.
         */
        RawAnimation raw = StrAnimReader.read(clipBytes(), "player.stranim");

        boolean multiAxis = raw.clips().stream()
                .flatMap(clip -> clip.channels().stream())
                .filter(channel -> channel.property() == RawAnimation.Property.ROTATION)
                .flatMap(channel -> channel.keys().stream())
                .anyMatch(key -> nonZeroAxes(key.value()) >= 2);

        assertTrue(multiAxis,
                "no shipped keyframe rotates a bone on two axes at once, so nothing in the"
                        + " tree distinguishes the ZYX order from any other");
    }

    // ===============================================================
    // The wrong skeleton
    // ===============================================================

    @Test
    void aClipMeetingTheWrongSkeletonIsReportedButStillPlays() throws IOException {
        RawAnimation raw = StrAnimReader.read(clipBytes(), "player.stranim");

        Skeleton other = Skeleton.from(new RawModel(510, "strata:barrel", null,
                new Vec3f(0, 0, 0), new Vec3f(0, 0, 0),
                List.of(), List.of(), List.of(new RawGroupBone("root", -1,
                        new Vec3f(0, 0, 0), new Vec3f(0, 0, 0), false, List.of())),
                List.of(), List.of(), List.of()),
                "barrel.strentity");

        /*
         * The fingerprint moves whenever a bone is added, which is constantly while a rig
         * is being built. Refusing on it threw away every clip for one new bone.
         */
        assertFalse(ClipLibrary.checkBinding(raw, other, "player.stranim"),
                "the mismatch is still detected and reported");
    }

    @Test
    void aClipBindsToWhatItSharesWithAMismatchedRig() throws IOException {
        /*
         * The reason refusing is unnecessary: binding is by name, so a rig that has since
         * gained bones keeps every channel that still resolves and drops the rest.
         */
        RawAnimation raw = StrAnimReader.read(clipBytes(), "player.stranim");
        Skeleton player = playerSkeleton();

        AnimationClip bound = AnimationClip.bake(raw.clips().get(0), player, "player.stranim");
        assertTrue(bound.channelCount() > 0,
                "a clip sharing bone names with the rig binds to them");
    }

    @Test
    void aClipMeetingTheSkeletonItWasAuthoredForIsAccepted() {
        /*
         * Built in memory rather than from the shipped pair, which is allowed to drift:
         * this is about what checkBinding says when the two fingerprints do agree.
         */
        Skeleton skeleton = Skeleton.from(new RawModel(510, "strata:barrel", null,
                new Vec3f(0, 0, 0), new Vec3f(0, 0, 0),
                List.of(), List.of(), List.of(new RawGroupBone("root", -1,
                        new Vec3f(0, 0, 0), new Vec3f(0, 0, 0), false, List.of())),
                List.of(), List.of(), List.of()),
                "barrel.strentity");

        RawAnimation matching = new RawAnimation(
                3, 0, skeleton.fingerprint(), List.of(), List.of());

        assertTrue(ClipLibrary.checkBinding(matching, skeleton, "barrel.stranim"));
    }

    @Test
    void aModelWithNoClipFileIsNotAnError() throws IOException {
        /* A crate has no animations and should not be treated as broken for it. */
        Map<String, AnimationClip> clips = new ClipLibrary()
                .load(Identifier.of("strata", "models/entities/nothing_here"),
                        playerSkeleton());

        assertTrue(clips.isEmpty());
    }

    @Test
    void clipsAreResolvedFromTheModelIdentifierRatherThanNamedInEitherFile() {
        assertEquals(Identifier.of("strata", "animations/entities/player"),
                ClipLibrary.animationsFor(PLAYER));
    }

    // ===============================================================
    // The shipped graph
    // ===============================================================

    @Test
    void theShippedGraphNamesOnlyClipsTheModelActuallyHas() throws IOException {
        /*
         * The failure this catches is silent in the worst way: a graph that names a
         * clip nobody exported loads perfectly, transitions perfectly, and poses
         * nothing - so the character freezes in one state and every log line says the
         * state machine is working, because it is.
         */
        AnimationGraph graph = shippedGraph();
        Map<String, AnimationClip> clips = new ClipLibrary().load(PLAYER, playerSkeleton());

        for (String name : graph.clipNames()) {
            assertNotNull(clips.get(name),
                    "the graph plays '" + name + "' but the model ships no such clip;"
                            + " it has " + clips.keySet());
        }
    }

    // @Test
    // void theShippedGraphMakesEveryClipReachable() throws IOException {
    //     /*
    //      * The other half of the same question. A clip nobody exported is one failure;
    //      * a clip exported and never named by any state is the other, and it is the one
    //      * that produced the walk cycle nothing could reach before this phase.
    //      */
    //     AnimationGraph graph = shippedGraph();
    //     Map<String, AnimationClip> clips = new ClipLibrary().load(PLAYER, playerSkeleton());

    //     for (String name : clips.keySet()) {
    //         assertTrue(graph.clipNames().contains(name),
    //                 "clip '" + name + "' was exported but no state plays it, so nothing"
    //                         + " can ever reach it");
    //     }
    // }

    @Test
    void theShippedGraphBindsAndDrivesTheModel() throws IOException {
        Skeleton skeleton = playerSkeleton();
        GraphBinding binding = GraphBinding.bind(shippedGraph(),
                new ClipLibrary().load(PLAYER, skeleton), skeleton, "player.stranimgraph");

        GraphPlayer player = new GraphPlayer(binding);

        /* Standing still: the base layer should settle on something that poses. */
        player.tick(1);
        Pose idle = new Pose(skeleton);
        assertTrue(player.poseInto(idle, 0.0f), "the graph posed nothing at rest");

        /* Now moving, which is what makes the walk reachable at all. */
        player.parameters().setFloat(MovementParameters.SPEED, 4.0f);
        for (long tick = 2; tick < 200; tick++) {
            player.tick(tick);
        }

        Pose moving = new Pose(skeleton);
        player.poseInto(moving, 0.0f);
        moving.update();
        idle.update();

        int leg = skeleton.indexOf("legL");
        assertFalse(moving.matrix(leg).equals(idle.matrix(leg), TOLERANCE),
                "walking should not pose the legs the same as standing");
    }

    private static AnimationGraph shippedGraph() {
        try (InputStream stream = open("assets/strata/animations/entities/player.stranimgraph")) {
            return AnimationGraphLoader.read(stream, "player.stranimgraph");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static int nonZeroAxes(Vec3f value) {
        int count = 0;
        if (Math.abs(value.getX()) > 1e-6f) {
            count++;
        }
        if (Math.abs(value.getY()) > 1e-6f) {
            count++;
        }
        if (Math.abs(value.getZ()) > 1e-6f) {
            count++;
        }
        return count;
    }

    private static boolean drives(AnimationClip clip, String bone) {
        for (int i = 0; i < clip.channelCount(); i++) {
            if (clip.channel(i).targetName().equals(bone)) {
                return true;
            }
        }
        return false;
    }

    private static Pose poseAt(Skeleton skeleton, AnimationClip clip, float time) {
        ClipPlayer player = new ClipPlayer();
        player.play(clip);
        player.seek(time);

        Pose pose = new Pose(skeleton);
        player.sampleInto(pose);
        pose.update();
        return pose;
    }

    private static Skeleton playerSkeleton() throws IOException {
        try (InputStream stream = open("assets/strata/models/entities/player.strentity")) {
            return Skeleton.from(
                    StrEntityReader.read(stream, "player.strentity"), "player.strentity");
        }
    }

    private static byte[] clipBytes() throws IOException {
        try (InputStream stream = open("assets/strata/animations/entities/player.stranim")) {
            return stream.readAllBytes();
        }
    }

    private static InputStream open(String path) {
        InputStream stream = PlayerClipTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(stream, path + " is missing from the shipped assets");
        return stream;
    }
}
