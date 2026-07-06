package engine.strata.core.entity;

import engine.strata.core.world.World;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.util.UUID;

// ===============================================================
// Entity
// ===============================================================

/**
 * The base of every world object: a positioned, orientable thing that ticks.
 *
 * <p>This is a modernized, minimal port of the original engine's {@code Entity}.
 * It keeps the parts the client and world need now &mdash; a double-precision
 * world position, a velocity, yaw/pitch look angles, collision dimensions from
 * the {@link EntityKey}, a stable {@link UUID}, and the previous-tick state used
 * to interpolate smoothly between fixed ticks &mdash; and omits the rigid-body,
 * animation, and model-capability machinery of the original, which belongs to
 * systems deferred to a later pass.
 *
 * <p>Simulation advances on the fixed tick via {@link #tick()}; rendering reads
 * interpolated position through {@link #interpolatedEyePosition} so motion is
 * smooth regardless of framerate.
 */
public abstract class Entity {

    protected final EntityKey<?> key;
    protected final World world;
    private final UUID uuid = UUID.randomUUID();

    protected final Vector3d position = new Vector3d();
    protected final Vector3d velocity = new Vector3d();

    private double prevX;
    private double prevY;
    private double prevZ;

    private float yaw = -90.0f;
    private float pitch = 0.0f;

    protected float eyeHeight = 1.62f;
    protected boolean noClip = true;

    // ===============================================================
    // Construction
    // ===============================================================

    protected Entity(EntityKey<?> key, World world) {
        this.key = key;
        this.world = world;
    }

    // ===============================================================
    // Simulation
    // ===============================================================

    /**
     * Advances the entity by one fixed tick. Subclasses override to add
     * behaviour and must call {@code super.tick()} first so the previous-tick
     * state is captured before this tick's changes.
     */
    public void tick() {
        prevX = position.x;
        prevY = position.y;
        prevZ = position.z;

        position.add(velocity);
    }

    /**
     * Moves the entity horizontally relative to its yaw, used by input-driven
     * movement. When {@link #noClip} is set the vertical component is applied too
     * for free flight.
     *
     * @param forward  forward/back amount, typically {@code -1..1}.
     * @param strafe   left/right amount, typically {@code -1..1}.
     * @param vertical up/down amount, applied only in noclip.
     * @param speed    blocks per tick.
     */
    public void moveRelative(float forward, float strafe, float vertical, float speed) {
        double yawRad = Math.toRadians(yaw);
        double sin = Math.sin(yawRad);
        double cos = Math.cos(yawRad);

        double dx = (forward * cos - strafe * sin) * speed;
        double dz = (forward * sin + strafe * cos) * speed;
        position.x += dx;
        position.z += dz;
        if (noClip) {
            position.y += vertical * speed;
        }
    }

    // ===============================================================
    // Interpolation & Rendering State
    // ===============================================================

    /**
     * Writes the interpolated eye position for smooth rendering between ticks.
     *
     * @param partialTicks interpolation factor in {@code [0,1]}.
     * @param out          receives the interpolated eye position.
     */
    public void interpolatedEyePosition(float partialTicks, Vector3f out) {
        double x = prevX + (position.x - prevX) * partialTicks;
        double y = prevY + (position.y - prevY) * partialTicks;
        double z = prevZ + (position.z - prevZ) * partialTicks;
        out.set((float) x, (float) (y + eyeHeight), (float) z);
    }

    // ===============================================================
    // Position & Orientation
    // ===============================================================

    public void setPosition(double x, double y, double z) {
        position.set(x, y, z);
        prevX = x;
        prevY = y;
        prevZ = z;
    }

    public Vector3d position() {
        return position;
    }

    public Vector3d velocity() {
        return velocity;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public void setYaw(float yaw) {
        this.yaw = yaw;
    }

    public void setPitch(float pitch) {
        this.pitch = Math.max(-89.0f, Math.min(89.0f, pitch));
    }

    public void addLook(float deltaYaw, float deltaPitch) {
        this.yaw += deltaYaw;
        setPitch(this.pitch + deltaPitch);
    }

    // ===============================================================
    // Identity & Properties
    // ===============================================================

    public UUID uuid() {
        return uuid;
    }

    public EntityKey<?> key() {
        return key;
    }

    public float eyeHeight() {
        return eyeHeight;
    }

    public boolean isNoClip() {
        return noClip;
    }

    public void setNoClip(boolean noClip) {
        this.noClip = noClip;
    }
}
