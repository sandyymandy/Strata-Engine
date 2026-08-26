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
import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.BlendSpace;
import engine.strata.common.entity.anim.Condition;
import engine.strata.common.entity.anim.GraphLayer;
import engine.strata.common.entity.anim.GraphState;
import engine.strata.common.entity.anim.LayerMask;
import engine.strata.common.entity.anim.Parameters;
import engine.strata.common.entity.anim.Transition;
import engine.strata.common.util.ServerTick;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// GraphPlayerTest
// ===============================================================

/**
 * The far side of the boundary: turning what a graph decided into a pose.
 *
 * <p>{@link engine.strata.common.entity.anim.GraphEvaluator} is tested on its own
 * with no clips at all, which is what the split in §19 buys. What is left here is
 * everything that needs a skeleton and keyframes &mdash; masks resolved to bone
 * indices, crossfades summed as offsets, blend spaces sampled by phase &mdash; and
 * none of it needs a device.
 */
final class GraphPlayerTest {

    private static final float TOLERANCE = 0.0001f;

    /** One block, in authored model units. */
    private static final float BLOCK = 32.0f;

    private static final long HZ = (long) ServerTick.TICKS_PER_SECOND;

    // ===============================================================
    // Masks
    // ===============================================================

    @Test
    void aMaskedLayerMovesOnlyTheBonesItNames() {
        /*
         * What makes "walking while waving" one graph rather than a combinatorial
         * explosion of walk-wave clips. The clip below turns every bone; the mask is
         * what stops it reaching the legs.
         */
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, maskedGraph(List.of("armR")), everythingClip());

        player.tick(1);
        Pose pose = new Pose(skeleton);
        player.poseInto(pose, 0.0f);
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        assertMoved(pose, rest, skeleton, "armR");
        assertStill(pose, rest, skeleton, "legL");
        assertStill(pose, rest, skeleton, "head");
    }

    @Test
    void aMaskBringsTheBonesBeneathItByDefault() {
        /*
         * Masking an upper arm without the forearm under it gives a shoulder that moves
         * and an arm that does not, which is never what anybody meant.
         */
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, maskedGraph(List.of("armR")), everythingClip());

        player.tick(1);
        Pose pose = new Pose(skeleton);
        player.poseInto(pose, 0.0f);
        pose.update();

        assertMoved(pose, skeleton.restWorldMatrices(), skeleton, "armLowerR");
    }

    @Test
    void anUnmaskedLayerMovesEverythingTheClipDoes() {
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, maskedGraph(List.of()), everythingClip());

        player.tick(1);
        Pose pose = new Pose(skeleton);
        player.poseInto(pose, 0.0f);
        pose.update();

        Matrix4f[] rest = skeleton.restWorldMatrices();
        assertMoved(pose, rest, skeleton, "armR");
        assertMoved(pose, rest, skeleton, "legL");
    }

    // ===============================================================
    // Crossfading
    // ===============================================================

    @Test
    void aCrossfadeSumsTheTwoClipsRatherThanPickingOne() {
        /*
         * The blend happens on additive offsets, before the tree walk, which is what
         * section 12 step 3 requires - and it falls out of the representation rather
         * than needing to be arranged. Halfway through a fade from a clip holding the
         * arm at zero to one holding it at ninety, the arm is at forty-five.
         */
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, fadingGraph(),
                clip("flat", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f), key(1.0f, 0.0f, 0.0f, 0.0f))),
                clip("raised", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 90.0f, 0.0f, 0.0f), key(1.0f, 90.0f, 0.0f, 0.0f))));

        player.parameters().setBoolean("go", true);
        player.tick(1);

        /* Halfway through a half-second fade. */
        player.tick(1 + HZ / 4);

        Pose faded = new Pose(skeleton);
        player.poseInto(faded, 0.0f);
        faded.update();

        Pose expected = new Pose(skeleton);
        expected.rotate(skeleton.indexOf("armR"), 45.0f, 0.0f, 0.0f);
        expected.update();

        int arm = skeleton.indexOf("armR");
        assertTrue(faded.matrix(arm).equals(expected.matrix(arm), 0.01f),
                "halfway between nought and ninety is forty-five");
    }

    @Test
    void onceTheFadeIsOverOnlyTheNewClipContributes() {
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, fadingGraph(),
                clip("flat", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f), key(1.0f, 0.0f, 0.0f, 0.0f))),
                clip("raised", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 90.0f, 0.0f, 0.0f), key(1.0f, 90.0f, 0.0f, 0.0f))));

        player.parameters().setBoolean("go", true);
        player.tick(1);
        player.tick(1 + HZ);

        Pose pose = new Pose(skeleton);
        player.poseInto(pose, 0.0f);
        pose.update();

        Pose expected = new Pose(skeleton);
        expected.rotate(skeleton.indexOf("armR"), 90.0f, 0.0f, 0.0f);
        expected.update();

        int arm = skeleton.indexOf("armR");
        assertTrue(pose.matrix(arm).equals(expected.matrix(arm), 0.01f));
    }

    // ===============================================================
    // Blend spaces
    // ===============================================================

    @Test
    void aBlendSpaceMixesItsPointsByTheParameter() {
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, blendGraph(),
                clip("slow", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f), key(1.0f, 0.0f, 0.0f, 0.0f))),
                clip("fast", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 40.0f, 0.0f, 0.0f), key(1.0f, 40.0f, 0.0f, 0.0f))));

        player.parameters().setFloat("speed", 2.0f);
        player.tick(1);

        Pose pose = new Pose(skeleton);
        player.poseInto(pose, 0.0f);
        pose.update();

        Pose expected = new Pose(skeleton);
        expected.rotate(skeleton.indexOf("armR"), 20.0f, 0.0f, 0.0f);
        expected.update();

        int arm = skeleton.indexOf("armR");
        assertTrue(pose.matrix(arm).equals(expected.matrix(arm), 0.01f),
                "halfway between the two points is halfway between their values");
    }

    @Test
    void aBlendSpaceSamplesItsClipsByPhaseSoTheyStayInStep() {
        /*
         * A walk of one second and a run of half a second sampled at the same absolute
         * time drift in and out of phase, and a character accelerating between them
         * appears to lose their footing. Sampled by fraction of their own length, the
         * feet land together.
         *
         * Both clips below reach their peak at their own halfway point. At a mix of the
         * two, both should be at their peak simultaneously - which they only are if the
         * phase is shared.
         */
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, blendGraph(),
                clip("slow", 2.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f),
                        key(1.0f, 60.0f, 0.0f, 0.0f),
                        key(2.0f, 0.0f, 0.0f, 0.0f))),
                clip("fast", 1.0f, channel("armR", Property.ROTATION,
                        key(0.0f, 0.0f, 0.0f, 0.0f),
                        key(0.5f, 60.0f, 0.0f, 0.0f),
                        key(1.0f, 0.0f, 0.0f, 0.0f))));

        /* An even mix, so the reference duration is one and a half seconds. */
        player.parameters().setFloat("speed", 2.0f);
        player.evaluator().forceState(0, "move", 0);
        player.tick((long) (HZ * 0.75));

        Pose pose = new Pose(skeleton);
        player.poseInto(pose, 0.0f);
        pose.update();

        /* Both clips at their own halfway point means both at sixty degrees. */
        Pose expected = new Pose(skeleton);
        expected.rotate(skeleton.indexOf("armR"), 60.0f, 0.0f, 0.0f);
        expected.update();

        int arm = skeleton.indexOf("armR");
        assertTrue(pose.matrix(arm).equals(expected.matrix(arm), 0.05f),
                "both clips should have reached their peak together");
    }

    // ===============================================================
    // Missing pieces
    // ===============================================================

    @Test
    void aStateWhoseClipTheModelLacksContributesNothing() {
        /*
         * A graph is often shared between models that differ in what they can do. A
         * creature with no attack clip should idle rather than fail to load.
         */
        Skeleton skeleton = rig();
        GraphPlayer player = playerOf(skeleton, maskedGraph(List.of()));

        player.tick(1);
        Pose pose = new Pose(skeleton);
        assertFalse(player.poseInto(pose, 0.0f));

        pose.update();
        Matrix4f[] rest = skeleton.restWorldMatrices();
        for (int bone = 0; bone < skeleton.size(); bone++) {
            assertTrue(pose.matrix(bone).equals(rest[bone], TOLERANCE));
        }
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    private static GraphPlayer playerOf(Skeleton skeleton, AnimationGraph graph,
                                        AnimationClip... clips) {
        Map<String, AnimationClip> library = new LinkedHashMap<>();
        for (AnimationClip clip : clips) {
            library.put(clip.name(), clip);
        }
        return new GraphPlayer(
                GraphBinding.bind(graph, library, skeleton, "test.stranimgraph"));
    }

    /** One layer, one state, playing "everything", masked as given. */
    private static AnimationGraph maskedGraph(List<String> mask) {
        return new AnimationGraph(1, Map.of(), List.of(new GraphLayer(
                "base",
                mask.isEmpty() ? LayerMask.ALL : new LayerMask(mask, true),
                1.0f, "only",
                Map.of("only", new GraphState("only", "everything", null,
                        GraphState.LoopMode.LOOP, 1.0f, 0.0f, false)),
                List.of())));
    }

    /** Two states and a half-second fade between them, driven by a boolean. */
    private static AnimationGraph fadingGraph() {
        Map<String, GraphState> states = new LinkedHashMap<>();
        states.put("from", new GraphState("from", "flat", null,
                GraphState.LoopMode.LOOP, 1.0f, 0.0f, false));
        states.put("to", new GraphState("to", "raised", null,
                GraphState.LoopMode.LOOP, 1.0f, 0.0f, false));

        return new AnimationGraph(1,
                Map.of("go", new Parameters.Declaration("go", Parameters.Kind.BOOLEAN, 0.0f)),
                List.of(new GraphLayer("base", LayerMask.ALL, 1.0f, "from", states,
                        List.of(new Transition("from", "to",
                                List.of(new Condition("go", Condition.Test.IS_TRUE, 0.0f)),
                                0.5f, Transition.NO_EXIT_TIME, false)))));
    }

    /** One blended state over two clips at zero and four. */
    private static AnimationGraph blendGraph() {
        BlendSpace blend = new BlendSpace("speed", null, List.of(
                new BlendSpace.Point("slow", 0.0f, 0.0f),
                new BlendSpace.Point("fast", 4.0f, 0.0f)));

        return new AnimationGraph(1,
                Map.of("speed", new Parameters.Declaration("speed",
                        Parameters.Kind.FLOAT, 0.0f)),
                List.of(new GraphLayer("base", LayerMask.ALL, 1.0f, "move",
                        Map.of("move", new GraphState("move", null, blend,
                                GraphState.LoopMode.LOOP, 1.0f, 0.0f, false)),
                        List.of())));
    }

    /** A clip that turns every bone in the rig, so a mask has something to stop. */
    private static AnimationClip everythingClip() {
        List<RawChannel> channels = new ArrayList<>();
        for (String bone : new String[] {"root", "torso", "head", "armR", "armLowerR", "legL"}) {
            channels.add(channel(bone, Property.ROTATION,
                    key(0.0f, 25.0f, 0.0f, 0.0f), key(1.0f, 25.0f, 0.0f, 0.0f)));
        }
        return AnimationClip.bake(
                new RawClip("everything", 1.0f,
                        LoopMode.LOOP,
                        channels, List.of()),
                rig(), "everything.stranim");
    }

    private static AnimationClip clip(String name, float duration, RawChannel... channels) {
        return AnimationClip.bake(
                new RawClip(name, duration,
                        LoopMode.LOOP,
                        List.of(channels), List.of()),
                rig(), name + ".stranim");
    }

    private static RawChannel channel(String bone, Property property, RawKey... keys) {
        return new RawChannel(bone, 0, property, Interpolation.LINEAR, List.of(keys));
    }

    private static RawKey key(float time, float x, float y, float z) {
        return new RawKey(time, Interpolation.LINEAR, new Vec3f(x, y, z), null, null);
    }

    private static void assertMoved(Pose pose, Matrix4f[] rest, Skeleton skeleton, String bone) {
        int index = skeleton.indexOf(bone);
        assertFalse(pose.matrix(index).equals(rest[index], TOLERANCE),
                bone + " should have moved");
    }

    private static void assertStill(Pose pose, Matrix4f[] rest, Skeleton skeleton, String bone) {
        int index = skeleton.indexOf(bone);
        assertTrue(pose.matrix(index).equals(rest[index], TOLERANCE),
                bone + " should not have moved");
    }

    /** A small humanoid with an arm that has a forearm under it. */
    private static Skeleton rig() {
        return Skeleton.from(new RawModel(510, "strata:rig", null,
                new Vec3f(0, 0, 0), new Vec3f(0, 0, 0),
                List.of(), List.of(), List.of(
                new RawGroupBone("root", -1, vec(0, 0, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("torso", 0, vec(0, BLOCK, 0), vec(0, 0, 0), false, List.of()),
                new RawGroupBone("head", 1, vec(0, BLOCK * 2, 0), vec(0, 0, 0),
                        false, List.of()),
                new RawGroupBone("armR", 1, vec(BLOCK / 2, BLOCK, 0), vec(0, 0, 0),
                        false, List.of()),
                new RawGroupBone("armLowerR", 3, vec(BLOCK / 2, BLOCK / 2, 0),
                        vec(0, 0, 0), false, List.of()),
                new RawGroupBone("legL", 0, vec(-BLOCK / 4, 0, 0), vec(0, 0, 0),
                        false, List.of())),
                List.of(), List.of(), List.of()),
                "rig.strentity");
    }

    private static Vec3f vec(float x, float y, float z) {
        return new Vec3f(x, y, z);
    }
}
