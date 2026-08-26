package engine.strata.client.network;

import engine.helios.physics.entity.EntityBody;
import engine.strata.common.entity.util.EntityKey;
import engine.strata.common.world.World;

// ===============================================================
// OtherClientPlayer
// ===============================================================

/**
 * Somebody else's player, present on this client but driven from elsewhere.
 *
 * <p>Everything about this one arrives: position, look, and what they are doing. It
 * produces no intent, because the person controlling it is not at this keyboard, and
 * it is drawn from whatever the last snapshot said.
 *
 * <p>It is still a {@code PlayerEntity}, so {@code isSelfStepped} is true and the
 * solver skips it. That is what stops this side computing an answer the connection is
 * about to deliver, and it is also why {@link #applyServerUpdate} has to move the
 * physics body itself: nothing else will.
 */
public final class OtherClientPlayerEntity extends AbstractClientPlayerEntity {

    /**
     * The two most recent authoritative positions, older first.
     *
     * <p>Kept here rather than read from {@code Entity.prevX}, which is captured by the
     * client's own tick. A remote player's position changes when a packet arrives, not
     * when this side ticks, so interpolating against the tick-captured pair blends two
     * copies of the same server position whenever an update runs late &mdash; smooth
     * while everything is healthy and wrong in exactly the case interpolation is for.
     */
    private double fromX, fromY, fromZ;
    private double toX, toY, toZ;

    private float fromYaw, fromPitch;
    private float toYaw, toPitch;

    /** Whether an authoritative update has ever arrived, so the first one does not lerp. */
    private boolean seen;

    public OtherClientPlayerEntity(EntityKey<?> key, World world) {
        super(key, world);
    }

    // ===============================================================
    // Server updates
    // ===============================================================

    /**
     * Takes an authoritative snapshot: this is where the player is, and this is what
     * the view will interpolate towards.
     *
     * <p>The entity's own position is set to exactly what the server said. The pair of
     * snapshots sits beside it rather than replacing it, because interpolation is a
     * view concern and a view concern that overwrote the authoritative position would
     * be this client deciding where somebody else is.
     *
     * <p>The physics body is moved with it. A remote player is never stepped, so its
     * body is written at construction and never again; left alone, the collision box
     * would stay at the position this player spawned at for the rest of the session.
     * {@link EntityBody#syncIn()} is the path for a position the entity layer set
     * directly, which is precisely what has just happened.
     *
     * @param x        authoritative world X.
     * @param y        authoritative world Y.
     * @param z        authoritative world Z.
     * @param yaw      authoritative yaw, in degrees.
     * @param pitch    authoritative pitch, in degrees.
     * @param onGround whether the server had them resting on a surface.
     */
    public void applyServerUpdate(double x, double y, double z,
                                  float yaw, float pitch, boolean onGround) {
        if (seen) {
            this.fromX = toX;
            this.fromY = toY;
            this.fromZ = toZ;
            this.fromYaw = toYaw;
            this.fromPitch = toPitch;
        } else {
            /* Nothing to come from, so the first update is both ends of the segment and
             * renders as itself rather than as a slide out of the origin. */
            this.fromX = x;
            this.fromY = y;
            this.fromZ = z;
            this.fromYaw = yaw;
            this.fromPitch = pitch;
            this.seen = true;
        }
        this.toX = x;
        this.toY = y;
        this.toZ = z;
        this.toYaw = yaw;
        this.toPitch = pitch;

        setPosition(x, y, z);
        setHeadYaw(yaw);
        setHeadPitch(pitch);
        setOnGround(onGround);

        EntityBody body = getWorld().getPhysicsManager().bodyOf(this);
        if (body != null) {
            body.syncIn();
        }
    }

    // ===============================================================
    // The view
    // ===============================================================

    /**
     * Where to draw this player, a fraction of the way between the last two
     * authoritative positions.
     *
     * <p>Takes the same factor the camera and the local player already use, so a remote
     * player and the world around them are drawn at one moment rather than at two.
     *
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     * @return interpolated world X.
     */
    public double renderX(float partialTicks) {
        return lerp(fromX, toX, partialTicks);
    }

    /**
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     * @return interpolated world Y.
     */
    public double renderY(float partialTicks) {
        return lerp(fromY, toY, partialTicks);
    }

    /**
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     * @return interpolated world Z.
     */
    public double renderZ(float partialTicks) {
        return lerp(fromZ, toZ, partialTicks);
    }

    /**
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     * @return interpolated yaw in degrees, taking the short way round.
     */
    public float renderYaw(float partialTicks) {
        return lerpAngle(fromYaw, toYaw, partialTicks);
    }

    /**
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     * @return interpolated pitch in degrees.
     */
    public float renderPitch(float partialTicks) {
        return lerpAngle(fromPitch, toPitch, partialTicks);
    }

    private static double lerp(double from, double to, float partialTicks) {
        return from + (to - from) * clamp(partialTicks);
    }

    /**
     * Interpolates two angles the short way round.
     *
     * <p>A player turning past due south crosses from 179 degrees to -179, which is two
     * degrees of turn and 358 degrees of linear interpolation. Without this a remote
     * player spins on the spot every time they look behind them.
     */
    private static float lerpAngle(float from, float to, float partialTicks) {
        float delta = to - from;
        while (delta < -180.0f) {
            delta += 360.0f;
        }
        while (delta > 180.0f) {
            delta -= 360.0f;
        }
        return from + delta * clamp(partialTicks);
    }

    /**
     * Holds the factor inside the segment it names.
     *
     * <p>A frame drawn after the tick it belongs to reports more than one whole tick of
     * progress, and extrapolating on that would put a remote player somewhere the server
     * has not said they are.
     */
    private static float clamp(float partialTicks) {
        return Math.max(0.0f, Math.min(1.0f, partialTicks));
    }
}
