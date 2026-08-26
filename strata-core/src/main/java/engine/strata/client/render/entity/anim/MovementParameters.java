package engine.strata.client.render.entity.anim;

import engine.strata.common.entity.anim.Parameters;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

// ===============================================================
// MovementParameters
// ===============================================================

/**
 * Locomotion parameters, worked out from movement the client already sees.
 *
 * <p>§9's rule, arriving early and for free: <b>the wire carries what the client
 * could not have worked out.</b> A client receives every entity's position every
 * tick, so how fast something is moving is a value it already holds — replicating
 * a {@code walk} state id would be sending a number twice. At three hundred
 * entities that is the difference between an animation packet per entity per state
 * change and nothing at all.
 *
 * <p>So this measures rather than receives, and everything it writes is marked
 * {@code derived} in the graph.
 *
 * <h2>Why the speed is smoothed</h2>
 *
 * <p>The positions this measures between are <em>interpolated</em>, sampled once a
 * frame, and a frame is not a fixed length. Differencing them gives a speed that
 * jitters by several percent frame to frame even at a constant walk, and a blend
 * space or a threshold driven from the raw value would flicker across its
 * boundary. A short exponential smoothing costs one multiply and removes it.
 *
 * <p>Smoothing also has to be frame-rate independent, or the same character would
 * accelerate into a run at different rates on two machines. The factor is
 * therefore raised to the elapsed time rather than applied per frame.
 */
public final class MovementParameters {

    /** The parameter a graph reads to know how fast something is going, in blocks/second. */
    public static final String SPEED = "speed";

    /** The parameter a graph reads to know whether something is on the ground. */
    public static final String GROUNDED = "grounded";

    /**
     * How much of the previous speed survives one second of smoothing.
     *
     * <p>Small, because this is here to take the jitter off a measurement rather
     * than to add weight to a character. A value large enough to feel like inertia
     * would make an animation lag the movement it is meant to describe.
     */
    private static final double SMOOTHING_PER_SECOND = 0.000_1;

    /** Below this, in blocks/second, an entity is treated as standing still. */
    private static final float STILL = 0.05f;

    /**
     * Above this, in blocks/second of vertical movement, an entity is treated as
     * airborne.
     *
     * <p>Measured rather than received for the same reason the speed is. It is a
     * coarse answer — a lift would read as flight — and it is honest about being
     * one: nothing needs better until something replicates the real ground flag.
     */
    private static final float AIRBORNE = 3.0f;

    /** One entity's last known position and the speed derived from it. */
    private static final class Motion {
        private double x;
        private double y;
        private double z;
        private float speed;
        private float vertical;
        private boolean seen;
    }

    private final Map<Integer, Motion> motions = new HashMap<>();

    /**
     * Measures one entity's movement and writes what it implies into a graph's
     * parameters.
     *
     * <p>The first frame an entity is seen produces no speed, because one position
     * is not a movement. That is one frame of idle on something that was already
     * running, which nobody can see, and it is far better than the alternative of
     * treating the distance from the origin as a velocity.
     *
     * @param entityId     which entity.
     * @param x            its interpolated world X.
     * @param y            its interpolated world Y.
     * @param z            its interpolated world Z.
     * @param deltaSeconds elapsed wall-clock seconds since the last frame.
     * @param parameters   the entity's graph parameters, written into.
     */
    public void measure(int entityId, double x, double y, double z,
                        float deltaSeconds, Parameters parameters) {

        Motion motion = motions.computeIfAbsent(entityId, key -> new Motion());

        if (motion.seen && deltaSeconds > 0.0f) {
            double dx = x - motion.x;
            double dz = z - motion.z;
            double dy = y - motion.y;

            float horizontal = (float) (Math.sqrt(dx * dx + dz * dz) / deltaSeconds);
            float vertical = (float) (Math.abs(dy) / deltaSeconds);

            /*
             * Raised to the elapsed time rather than applied per frame, so that a machine
             * running at thirty frames a second reaches the same speed at the same moment
             * as one running at two hundred.
             */
            double keep = Math.pow(SMOOTHING_PER_SECOND, deltaSeconds);
            motion.speed = (float) (motion.speed * keep + horizontal * (1.0 - keep));
            motion.vertical = (float) (motion.vertical * keep + vertical * (1.0 - keep));
        }

        motion.x = x;
        motion.y = y;
        motion.z = z;
        motion.seen = true;

        parameters.setFloat(SPEED, motion.speed < STILL ? 0.0f : motion.speed);
        parameters.setBoolean(GROUNDED, motion.vertical < AIRBORNE);
    }

    /**
     * Drops entities that are no longer being drawn.
     *
     * @param live the entity ids still in view.
     */
    public void retain(Set<Integer> live) {
        if (motions.size() > live.size()) {
            motions.keySet().retainAll(live);
        }
    }

    /**
     * @param entityId which entity.
     * @return its smoothed horizontal speed in blocks per second, or {@code 0}.
     */
    public float speedOf(int entityId) {
        Motion motion = motions.get(entityId);
        return motion == null ? 0.0f : motion.speed;
    }
}
