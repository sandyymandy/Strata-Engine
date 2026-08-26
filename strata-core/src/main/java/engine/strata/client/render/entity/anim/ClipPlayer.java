package engine.strata.client.render.entity.anim;

import engine.strata.client.render.entity.pose.Pose;

import java.util.Arrays;

// ===============================================================
// ClipPlayer
// ===============================================================

/**
 * A playhead over one clip, and the per-channel cursors that make sampling it
 * cheap.
 *
 * <p>One of these per entity that is animating. Everything here is what differs
 * between two characters playing the same clip: how far in each is, and where
 * each channel's last sample left off. The clip itself is shared and immutable.
 *
 * <h2>The split this keeps</h2>
 *
 * <p>{@link #sampleInto} is the whole decision &mdash; what is playing, how far
 * in, and what values that produces &mdash; and it writes into a {@link Pose},
 * which is plain arithmetic over plain arrays. Nothing here touches a device, a
 * draw list or the world, so a test asserts the pose a clip produces at a given
 * time with no GPU, which is the same seam that made
 * {@link engine.strata.client.render.entity.EntitySelection} testable.
 *
 * <h2>Composing, not overwriting</h2>
 *
 * <p>Values are <em>added</em> to the pose. &sect;12 fixes the order: clip layers
 * first, then procedural corrections like head-look, then the tree walk. Because
 * a pose adds rather than assigns, a clip that animates the head and a head-look
 * that turns it compose, and the head-look wins the argument by arriving second
 * rather than by clearing what came before.
 */
public final class ClipPlayer {

    private AnimationClip clip;

    /** Seconds since the clip started, which may exceed its duration. */
    private float elapsed;

    /** Playback rate, so one clip can serve a walk and a run. */
    private float speed = 1.0f;

    /**
     * The keyframe each channel last sampled at.
     *
     * <p>Here rather than on the channel because a channel is shared by every
     * entity playing the clip, and a cursor is the one part of sampling that is
     * per-playback. Three hundred characters walking hold three hundred of these
     * and one set of channels.
     */
    private int[] cursors = new int[0];

    /** Scratch for one channel's three values; reused so sampling allocates nothing. */
    private final float[] sample = new float[3];

    // ===============================================================
    // What is playing
    // ===============================================================

    /**
     * Starts a clip from the beginning.
     *
     * <p>Restarting the clip already playing rewinds it, which is what a caller
     * asking for it again almost always means. Deciding whether that is right for
     * a given transition is the state machine's job, not this one's.
     *
     * @param clip the clip to play, or {@code null} to stop.
     */
    public void play(AnimationClip clip) {
        this.clip = clip;
        this.elapsed = 0.0f;
        int channels = clip == null ? 0 : clip.channelCount();
        if (cursors.length < channels) {
            cursors = new int[channels];
        } else {
            Arrays.fill(cursors, 0);
        }
    }

    /** Stops playing, leaving the pose to whatever else writes into it. */
    public void stop() {
        this.clip = null;
    }

    /**
     * Advances the playhead.
     *
     * @param deltaSeconds wall-clock seconds since the last frame.
     */
    public void advance(float deltaSeconds) {
        if (clip == null) {
            return;
        }
        elapsed += deltaSeconds * speed;
    }

    // ===============================================================
    // Sampling
    // ===============================================================

    /**
     * Samples every channel at the current playhead and adds it to a pose.
     *
     * <p>A finished non-looping clip still writes: its final pose is the pose it
     * ended in, and a character whose landing recovery vanished the instant it
     * completed would snap back to bind pose for a frame. Whether it should still
     * be playing at all is the caller's question.
     *
     * @param pose the pose to add into.
     * @return {@code true} if anything was written.
     */
    public boolean sampleInto(Pose pose) {
        if (clip == null) {
            return false;
        }

        float time = clip.timeAt(elapsed);
        int count = clip.channelCount();

        for (int i = 0; i < count; i++) {
            Channel channel = clip.channel(i);
            cursors[i] = channel.sample(time, cursors[i], sample);
            pose.add(channel.bone(), channel.poseOffset(), sample[0], sample[1], sample[2]);
        }
        return count > 0;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the clip playing, or {@code null}. */
    public AnimationClip clip() {
        return clip;
    }

    /** @return {@code true} while a clip is playing. */
    public boolean isPlaying() {
        return clip != null;
    }

    /** @return seconds since the clip started, unwrapped by any loop. */
    public float elapsed() {
        return elapsed;
    }

    /** @return where on the clip's own timeline the playhead sits. */
    public float time() {
        return clip == null ? 0.0f : clip.timeAt(elapsed);
    }

    /** @return {@code true} once a non-looping clip has run past its end. */
    public boolean hasFinished() {
        return clip != null && clip.hasFinished(elapsed);
    }

    /**
     * Sets the playhead directly, which is what a test and a scrubbed timeline
     * both want.
     *
     * @param seconds since the clip started.
     */
    public void seek(float seconds) {
        this.elapsed = seconds;
    }

    /** @return the playback rate. */
    public float speed() {
        return speed;
    }

    /**
     * @param speed the playback rate; {@code 1} is as authored.
     */
    public void setSpeed(float speed) {
        this.speed = speed;
    }
}
