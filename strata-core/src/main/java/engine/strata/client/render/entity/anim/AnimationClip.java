package engine.strata.client.render.entity.anim;

import engine.strata.client.render.entity.format.RawAnimation.LoopMode;
import engine.strata.client.render.entity.format.RawAnimation.RawChannel;
import engine.strata.client.render.entity.format.RawAnimation.RawClip;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

// ===============================================================
// AnimationClip
// ===============================================================

/**
 * One clip, baked against one skeleton and ready to play.
 *
 * <p>Immutable and shared: three hundred characters walking play the same clip
 * object, and everything that differs between them &mdash; where the playhead
 * is, which keyframe each channel last sampled &mdash; belongs to
 * {@link ClipPlayer} rather than here. A clip that held a playhead could be
 * played by exactly one entity.
 *
 * <p>Bound to a skeleton at bake, which is why {@link ClipLibrary} keys its cache
 * on the pair. The same file baked against two different models produces two
 * clips whose channels resolve to different bone indices.
 */
public final class AnimationClip {

    private static final Logger LOG = CoreLogger.get(AnimationClip.class);

    private final String name;
    private final float duration;
    private final LoopMode loop;
    private final Channel[] channels;

    private AnimationClip(String name, float duration, LoopMode loop, Channel[] channels) {
        this.name = name;
        this.duration = duration;
        this.loop = loop;
        this.channels = channels;
    }

    // ===============================================================
    // Baking
    // ===============================================================

    /**
     * Bakes a parsed clip against a skeleton.
     *
     * <p>Channels naming a bone the model does not have are dropped, not kept as
     * no-ops: a dropped channel costs nothing per frame, and a kept one would be
     * sampled three hundred times a frame to write into bone {@code -1}. They are
     * named once in a warning, because a clip that animates nothing is otherwise
     * indistinguishable from a clip that is not playing.
     *
     * @param raw      the parsed clip.
     * @param skeleton the skeleton to resolve channel targets against.
     * @param source   the file it came from, quoted in any message.
     * @return the baked clip.
     */
    public static AnimationClip bake(RawClip raw, Skeleton skeleton, String source) {
        List<Channel> baked = new ArrayList<>(raw.channels().size());
        Set<String> unbound = new LinkedHashSet<>();

        Set<String> simulated = new LinkedHashSet<>();

        for (RawChannel channel : raw.channels()) {
            Channel resolved = Channel.bake(channel, skeleton, raw.loop());
            if (resolved.bone() < 0) {
                unbound.add(channel.targetName());
                continue;
            }
            /*
             * A simulated armature is not animation-driven, and that is the whole of what
             * the flag means. Dropped at bake rather than ignored per frame: a keyed
             * channel fighting the solver every tick is the failure this prevents, and it
             * costs nothing to leave the channel out of the clip entirely.
             */
            if (skeleton.bone(resolved.bone()).physicsSimulated()) {
                simulated.add(channel.targetName());
                continue;
            }
            baked.add(resolved);
        }

        if (!unbound.isEmpty()) {
            LOG.warn("Clip '{}' in {} targets {} bone(s) this model does not have: {}",
                    raw.name(), source, unbound.size(), String.join(", ", unbound));
        }

        if (!simulated.isEmpty()) {
            LOG.debug("Clip '{}' in {} keys {} bone(s) belonging to a simulated armature,"
                    + " which the solver drives instead: {}",
                    raw.name(), source, simulated.size(), String.join(", ", simulated));
        }

        if (baked.isEmpty()) {
            LOG.warn("Clip '{}' in {} binds to no bones at all and will do nothing",
                    raw.name(), source);
        }

        return new AnimationClip(raw.name(), raw.duration(), raw.loop(),
                baked.toArray(new Channel[0]));
    }

    // ===============================================================
    // Playing
    // ===============================================================

    /**
     * Maps a playhead onto this clip's timeline, honouring its loop mode.
     *
     * <p>Separated from any actual sampling so a test can ask "where is a clip at
     * nine seconds" without a skeleton, and so the loop arithmetic &mdash; the
     * part that is easy to get wrong at exactly the seam &mdash; is one short
     * method rather than a branch inside the sampler.
     *
     * @param elapsed seconds since the clip started, which may exceed its duration.
     * @return the time to sample at, inside {@code [0, duration]}.
     */
    public float timeAt(float elapsed) {
        return timeAt(elapsed, loop);
    }

    /**
     * Maps a playhead onto this clip's timeline under a loop mode of the caller's
     * choosing.
     *
     * <p>The overload a graph uses. A state declares its own loop mode, and it
     * wins: the same clip may be a looping idle in one state and a one-shot in
     * another, and re-exporting it twice to say so would be absurd.
     *
     * @param elapsed seconds since the clip started.
     * @param mode    what to do at the end.
     * @return the time to sample at, inside {@code [0, duration]}.
     */
    public float timeAt(float elapsed, LoopMode mode) {
        if (elapsed <= 0.0f || duration <= 0.0f) {
            return 0.0f;
        }
        if (elapsed < duration) {
            return elapsed;
        }
        /*
         * ONCE and HOLD both end at the last frame. What separates them is whether the
         * player keeps contributing at all, which is the player's question rather than
         * the timeline's - a clip that has finished still has a final pose.
         */
        return mode == LoopMode.LOOP ? elapsed % duration : duration;
    }

    /**
     * @param elapsed seconds since the clip started.
     * @return {@code true} once a non-looping clip has run past its end.
     */
    public boolean hasFinished(float elapsed) {
        return loop != LoopMode.LOOP && duration > 0.0f && elapsed >= duration;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the clip's authored name. */
    public String name() {
        return name;
    }

    /** @return how long it runs, in seconds. */
    public float duration() {
        return duration;
    }

    /** @return what it does at the end. */
    public LoopMode loop() {
        return loop;
    }

    /** @return how many channels it drives. */
    public int channelCount() {
        return channels.length;
    }

    /**
     * @param index the channel index.
     * @return the channel at {@code index}.
     */
    public Channel channel(int index) {
        return channels[index];
    }
}
