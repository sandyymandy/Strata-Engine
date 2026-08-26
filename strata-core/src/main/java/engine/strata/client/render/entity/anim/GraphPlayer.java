package engine.strata.client.render.entity.anim;

import engine.strata.client.render.entity.format.RawAnimation;
import engine.strata.client.render.entity.pose.Pose;
import engine.strata.common.entity.anim.BlendSpace;
import engine.strata.common.entity.anim.GraphEvaluator;
import engine.strata.common.entity.anim.GraphState;
import engine.strata.common.entity.anim.Parameters;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// GraphPlayer
// ===============================================================

/**
 * One entity's graph, playing.
 *
 * <p>Holds a {@link GraphEvaluator} — which decides, in {@code common}, knowing
 * nothing about clips — and turns what it decides into weighted samples written
 * into a {@link Pose}. The split down the middle of this class is the same one
 * §19 draws through the whole system: the decision is shared and testable without
 * a device, and only the sampling on the far side of it knows what a keyframe is.
 *
 * <h2>Crossfades blend offsets, not matrices</h2>
 *
 * <p>A pose holds additive offsets and the tree walk runs afterwards, so adding
 * two clips at complementary weights <em>is</em> a blend on each node's local
 * transform — which is what §12 step 3 requires. It falls out of the
 * representation rather than needing to be arranged. Blending world matrices
 * instead would pull a skeleton apart at every joint that moved.
 */
public final class GraphPlayer {

    private final GraphBinding binding;
    private final GraphEvaluator evaluator;

    /**
     * A sampling cursor per channel, per clip this entity has played.
     *
     * <p>Keyed by identity because clips are shared and interned by the library, and
     * because a hash of a clip would mean hashing its arrays. Small: a character
     * plays two or three clips at once at the very most, and the map only grows to
     * whatever it has actually reached.
     */
    private final Map<AnimationClip, int[]> cursors = new IdentityHashMap<>();

    /** Reused so that posing allocates nothing. */
    private final float[] sample = new float[3];
    private final float[] blendWeights;

    /**
     * @param binding the graph, bound to this entity's model.
     */
    public GraphPlayer(GraphBinding binding) {
        this.binding = binding;
        this.evaluator = new GraphEvaluator(binding.graph());
        this.blendWeights = new float[binding.maxBlendPoints()];
    }

    // ===============================================================
    // Deciding
    // ===============================================================

    /**
     * Advances the state machine to a tick.
     *
     * @param tick the current server tick, estimated or authoritative.
     */
    public void tick(long tick) {
        evaluator.tick(tick);
    }

    /** @return the parameters gameplay sets; the only way to influence what plays. */
    public Parameters parameters() {
        return evaluator.parameters();
    }

    /** @return the evaluator, for a debug readout and for §9 to replicate from. */
    public GraphEvaluator evaluator() {
        return evaluator;
    }

    // ===============================================================
    // Posing
    // ===============================================================

    /**
     * Writes everything currently playing into a pose.
     *
     * <p>Layers in declared order, and within a layer the outgoing state before the
     * incoming one, so that the order §12 fixes holds all the way down. Because
     * every write is additive, that order decides who wins an argument without
     * anybody having to clear anything first.
     *
     * @param pose        the pose to add into.
     * @param partialTick how far into the current tick, so playback is smooth
     *                    between ticks rather than stepped.
     * @return {@code true} if anything was written.
     */
    public boolean poseInto(Pose pose, float partialTick) {
        List<GraphEvaluator.Playback> playing = evaluator.playback(partialTick);
        boolean wrote = false;

        for (GraphEvaluator.Playback entry : playing) {
            if (entry.weight() <= 0.0f) {
                continue;
            }
            boolean[] mask = binding.mask(entry.layer());
            wrote |= play(entry.state(), entry.seconds(), entry.weight(), mask, pose);
        }
        return wrote;
    }

    private boolean play(GraphState state, float seconds, float weight,
                         boolean[] mask, Pose pose) {
        if (state.isBlended()) {
            return playBlend(state, seconds, weight, mask, pose);
        }
        AnimationClip clip = binding.clip(state.clip());
        if (clip == null) {
            return false;
        }
        return sample(clip, clip.timeAt(seconds, loopOf(state)), weight, mask, pose);
    }

    /**
     * Plays a blend space, every point at its own weight.
     *
     * <p>Sampled by <em>phase</em> rather than by absolute time: each clip is read
     * at the same fraction of its own length, scaled by the mix's weighted-average
     * duration. A walk and a run sampled at the same second drift in and out of
     * step with each other, and a character accelerating between them appears to
     * lose their footing — which is the one thing a locomotion blend space exists
     * to prevent.
     */
    private boolean playBlend(GraphState state, float seconds, float weight,
                              boolean[] mask, Pose pose) {
        BlendSpace blend = state.blend();
        blend.weigh(evaluator.parameters(), blendWeights);

        float reference = binding.referenceDuration(blend, blendWeights);
        if (reference <= 0.0f) {
            return false;
        }

        float phase = seconds / reference;
        if (state.loop() == GraphState.LoopMode.LOOP) {
            phase -= (float) Math.floor(phase);
        } else {
            phase = Math.min(phase, 1.0f);
        }

        List<BlendSpace.Point> points = blend.points();
        boolean wrote = false;

        for (int i = 0; i < points.size(); i++) {
            float pointWeight = blendWeights[i];
            if (pointWeight <= 0.0f) {
                continue;
            }
            AnimationClip clip = binding.clip(points.get(i).clip());
            if (clip == null) {
                continue;
            }
            wrote |= sample(clip, phase * clip.duration(),
                    weight * pointWeight, mask, pose);
        }
        return wrote;
    }

    /**
     * Samples one clip at one time and adds it in at one weight.
     *
     * <p>A masked-out channel is skipped rather than sampled and discarded, so a
     * layer restricted to two bones costs two bones. Its cursor does not advance
     * with it, which is harmless: the sampler falls back to a search when time has
     * moved somewhere the cursor did not expect, and that is exactly this case.
     */
    private boolean sample(AnimationClip clip, float time, float weight,
                           boolean[] mask, Pose pose) {
        int count = clip.channelCount();
        if (count == 0) {
            return false;
        }
        int[] cursor = cursors.computeIfAbsent(clip, key -> new int[key.channelCount()]);
        boolean wrote = false;

        for (int i = 0; i < count; i++) {
            Channel channel = clip.channel(i);
            int bone = channel.bone();
            if (mask != null && !mask[bone]) {
                continue;
            }
            cursor[i] = channel.sample(time, cursor[i], sample);
            pose.add(bone, channel.poseOffset(),
                    sample[0] * weight, sample[1] * weight, sample[2] * weight);
            wrote = true;
        }
        return wrote;
    }

    /**
     * The clip loop mode a graph state asks for.
     *
     * <p>Two enums with the same three constants, translated here, and that is the
     * boundary's price: {@link GraphState.LoopMode} lives in {@code common} where a
     * state machine belongs and {@link RawAnimation.LoopMode} lives under
     * {@code client.render} where a file format belongs, and {@code common} may not
     * see the second. Cheap, and it buys a state machine that provably cannot reach
     * a keyframe.
     */
    private static RawAnimation.LoopMode loopOf(GraphState state) {
        return switch (state.loop()) {
            case ONCE -> RawAnimation.LoopMode.ONCE;
            case LOOP -> RawAnimation.LoopMode.LOOP;
            case HOLD -> RawAnimation.LoopMode.HOLD;
        };
    }
}
