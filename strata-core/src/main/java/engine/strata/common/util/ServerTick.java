package engine.strata.common.util;

import engine.helios.physics.core.PhysicsConfig;
import org.apache.logging.log4j.Logger;

// ===============================================================
// ServerTick
// ===============================================================

/**
 * The client's estimate of what tick the server is on.
 *
 * <p>The server's own counter is a plain monotonic {@code long} and needs nothing
 * from this class: it <em>is</em> the answer. This is the other side of that — a
 * client advancing its own copy at the same fixed rate and correcting it against
 * the stamps that arrive on packets.
 *
 * <p>Everything timed wants this and none of it can have it today. Animation
 * needs it so that a state which began on the server at tick N begins on every
 * client at tick N; a cutscene needs several entities on one timeline, which is
 * the case that per-entity elapsed counters cannot serve. Cooldowns drawn
 * client-side, timed world events and day/night all want the same thing.
 *
 * <h2>The correction adjusts the rate, never the offset</h2>
 *
 * <p>The obvious implementation adds the error to the estimate and is wrong in one
 * specific way: whenever the estimate is <em>ahead</em> of the server, the error is
 * negative and the clock steps backwards. A backwards clock steps every playing
 * animation and every running cutscene backwards with it, which is a far worse
 * artefact than the drift it was correcting.
 *
 * <p>So an advance is the elapsed time plus at most {@link #MAX_RATE_ADJUSTMENT}
 * of it. The correction is therefore bounded below by {@code -elapsed}, the sum
 * cannot be negative, and the clock is monotonic by construction rather than by
 * care. Being behind makes it run fast for a while; being ahead makes it run slow.
 *
 * <h2>What it does not correct for</h2>
 *
 * <p>An observation is the tick the server held when it <em>sent</em> the packet,
 * so an estimate that tracks observations faithfully sits one-way latency behind
 * the server, and two clients sit behind it by different amounts. {@link
 * #observe(long, double)} takes the travel time so a caller that has measured it
 * can close that gap; nothing measures it yet, and the single-argument form says
 * so by name.
 *
 * <p>This is deliberate rather than forgotten. A round trip is what measures
 * travel time, §9 needs one for its own reasons, and inventing a second
 * measurement here would be a second thing to disagree with it.
 */
public final class ServerTick {

    private static final Logger LOG = CoreLogger.get(ServerTick.class);

    /**
     * The rate both sides step at.
     *
     * <p>Sourced from {@link PhysicsConfig} rather than restated, so that the
     * clock, the loop and the physics timestep cannot drift apart — a clock that
     * counted at a different rate from the simulation it timed would accumulate
     * error forever and look like a network problem.
     */
    public static final double TICKS_PER_SECOND = PhysicsConfig.TICKS_PER_SECOND;

    /** Seconds in one tick. */
    public static final double SECONDS_PER_TICK = 1.0 / TICKS_PER_SECOND;

    /**
     * How much faster or slower than real time the estimate may run while it is
     * catching up.
     *
     * <p>Ten percent is fast enough to absorb ordinary jitter within a second and
     * slow enough that nothing on screen reads as speeding up. It also has to stay
     * strictly below one, because that is what makes an advance non-negative and
     * therefore the clock monotonic.
     */
    public static final double MAX_RATE_ADJUSTMENT = 0.10;

    /**
     * How far wrong the estimate has to be before it is abandoned rather than
     * eased.
     *
     * <p>Half a second. Ordinary drift and jitter are a few ticks; anything past
     * this is a client that was suspended, a link that stalled, or a server that
     * restarted, and easing across four minutes of it at ten percent would take
     * forty. A reset is visible and says so in the log, which is the right
     * outcome for something that was not a drift.
     */
    public static final double RESET_THRESHOLD_TICKS = TICKS_PER_SECOND / 2.0;

    /** Fractional so that a partial tick is available for interpolation. */
    private double estimate;

    /** Error still to be worked off, in ticks. Positive means the server is ahead. */
    private double pending;

    private boolean started;

    // ===============================================================
    // Starting
    // ===============================================================

    /**
     * Sets the estimate outright, discarding any correction in progress.
     *
     * <p>What a client does when it joins and is told a value for the first time,
     * and what {@link #observe} falls back to when the estimate is too far wrong
     * to be worth easing.
     *
     * @param tick the server's tick.
     */
    public void set(long tick) {
        this.estimate = tick;
        this.pending = 0.0;
        this.started = true;
    }

    /** @return {@code true} once this clock has been given a value to count from. */
    public boolean isStarted() {
        return started;
    }

    // ===============================================================
    // Running
    // ===============================================================

    /**
     * Advances the estimate, working off part of any outstanding error.
     *
     * <p>Does nothing before {@link #set}: a clock counting up from zero because
     * it has not been told the time is worse than a clock that admits it does not
     * know, since everything downstream would treat the count as meaningful.
     *
     * @param deltaSeconds elapsed wall-clock seconds.
     */
    public void advance(double deltaSeconds) {
        if (!started || deltaSeconds <= 0.0) {
            return;
        }

        double elapsed = deltaSeconds * TICKS_PER_SECOND;
        double allowed = elapsed * MAX_RATE_ADJUSTMENT;
        double correction = Math.max(-allowed, Math.min(allowed, pending));

        estimate += elapsed + correction;
        pending -= correction;
    }

    /**
     * Takes the tick a packet was stamped with.
     *
     * <p>The single-argument form, which does not compensate for how long the
     * packet took to arrive and so leaves the estimate one-way latency behind the
     * server. Named plainly rather than hidden behind a zero, because that lag is
     * a property every caller currently has and ought to be able to see.
     *
     * @param observedTick the tick the server held when it sent the packet.
     */
    public void observeUncompensated(long observedTick) {
        observe(observedTick, 0.0);
    }

    /**
     * Takes the tick a packet was stamped with, allowing for its travel time.
     *
     * <p>Replaces any outstanding error rather than accumulating it: the newest
     * observation is the best available statement of how wrong the estimate is,
     * and adding successive errors would chase the same drift several times over
     * and overshoot.
     *
     * @param observedTick   the tick the server held when it sent the packet.
     * @param travelSeconds  how long the packet took to arrive, or {@code 0} when
     *                       nothing has measured it.
     */
    public void observe(long observedTick, double travelSeconds) {
        double actual = observedTick + travelSeconds * TICKS_PER_SECOND;

        if (!started) {
            set(Math.round(actual));
            return;
        }

        double error = actual - estimate;
        if (Math.abs(error) > RESET_THRESHOLD_TICKS) {
            /*
             * Not a drift. A suspended client, a stalled link, or a server that restarted
             * underneath this one - and easing across it would spend minutes visibly
             * wrong. Loud, because a clock that resets twice is telling you something the
             * clock is not the cause of.
             */
            LOG.warn("Server tick estimate was {} tick(s) out ({} against {}); resetting"
                            + " rather than easing", String.format("%.1f", error),
                    String.format("%.1f", estimate), observedTick);
            set(Math.round(actual));
            return;
        }
        pending = error;
    }

    // ===============================================================
    // Reading
    // ===============================================================

    /**
     * @return the estimated server tick, or {@code 0} before this clock has been
     *         started.
     */
    public long tick() {
        return (long) Math.floor(estimate);
    }

    /**
     * @return how far through the current tick the estimate sits, in {@code [0,1)}.
     *         What a caller interpolating between two ticks wants.
     */
    public double partial() {
        return estimate - Math.floor(estimate);
    }

    /** @return the estimate including its fraction, which is what timing maths wants. */
    public double fractionalTick() {
        return estimate;
    }

    /**
     * @return how many ticks of correction are still outstanding. Positive means
     *         the server is believed to be ahead. Exposed for the debug readout and
     *         for tests; nothing should be making decisions on it.
     */
    public double pendingCorrection() {
        return pending;
    }

    /**
     * Converts a count of ticks to seconds, which is what a duration authored in
     * ticks needs before it can be compared to anything wall-clock.
     *
     * @param ticks a number of ticks.
     * @return the same span in seconds.
     */
    public static double toSeconds(double ticks) {
        return ticks * SECONDS_PER_TICK;
    }

    /**
     * Converts seconds to ticks.
     *
     * @param seconds a span of time.
     * @return the same span in ticks.
     */
    public static double toTicks(double seconds) {
        return seconds * TICKS_PER_SECOND;
    }
}
