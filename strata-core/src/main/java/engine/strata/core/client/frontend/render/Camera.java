package engine.strata.core.client.frontend.render;

import engine.helios.rendering.camera.CameraView;
import engine.strata.core.entity.Entity;
import org.joml.Matrix4f;
import org.joml.Vector3f;

// ===============================================================
// Camera
// ===============================================================

/**
 * The client camera. Produces the per-frame {@link CameraView} the deferred
 * renderer consumes, derived from a focused {@link Entity}'s interpolated
 * position and look angles.
 *
 * <p>The camera does not own movement; it follows whatever entity it is focused
 * on (normally the player), reading that entity's eye position and yaw/pitch.
 * This keeps input and simulation in the entity/world layer and leaves the
 * camera as a pure view producer, matching the original engine's separation of a
 * camera from the entity it tracks.
 *
 * <p>The projection is built Vulkan-correct: a flipped Y and a {@code [0,1]}
 * depth range, so world geometry is not rendered upside down.
 */
public final class Camera {

    private Entity focus;

    private float fovDegrees = 70.0f;
    private float nearPlane = 0.1f;
    private float farPlane = 1000.0f;
    private float aspectRatio = 16.0f / 9.0f;

    private final Vector3f eye = new Vector3f();

    // ===============================================================
    // Focus
    // ===============================================================

    /**
     * Sets the entity this camera tracks.
     *
     * @param focus the focused entity (typically the player).
     */
    public void setFocus(Entity focus) {
        this.focus = focus;
    }

    /** @return the entity this camera is tracking, or {@code null}. */
    public Entity getFocusedEntity() {
        return focus;
    }

    // ===============================================================
    // View Production
    // ===============================================================

    /**
     * Builds the immutable camera view for the current frame from the focused
     * entity's interpolated eye position and look angles.
     *
     * @param partialTicks the fixed-tick interpolation factor in {@code [0,1]}.
     * @return the camera view, or a default overhead view if nothing is focused.
     */
    public CameraView toView(float partialTicks) {
        if (focus == null) {
            return overhead();
        }

        focus.interpolatedEyePosition(partialTicks, eye);
        float yaw = focus.yaw();
        float pitch = focus.pitch();

        Vector3f forward = forwardVector(yaw, pitch);
        Vector3f target = new Vector3f(eye).add(forward);

        Matrix4f projection = new Matrix4f()
                .perspective((float) Math.toRadians(fovDegrees), aspectRatio,
                        nearPlane, farPlane, true);
        projection.m11(projection.m11() * -1.0f);

        Matrix4f view = new Matrix4f().lookAt(eye, target, new Vector3f(0.0f, 1.0f, 0.0f));
        return new CameraView(projection, view, eye, nearPlane, farPlane);
    }

    private CameraView overhead() {
        Vector3f pos = new Vector3f(0.0f, 96.0f, 0.0f);
        Matrix4f projection = new Matrix4f()
                .perspective((float) Math.toRadians(fovDegrees), aspectRatio,
                        nearPlane, farPlane, true);
        projection.m11(projection.m11() * -1.0f);
        Matrix4f view = new Matrix4f().lookAt(pos,
                new Vector3f(0.0f, 0.0f, 0.0f), new Vector3f(0.0f, 0.0f, -1.0f));
        return new CameraView(projection, view, pos, nearPlane, farPlane);
    }

    /**
     * Computes a forward unit vector from yaw and pitch in degrees, matching the
     * world's convention (yaw around Y, pitch around the horizontal).
     */
    public static Vector3f forwardVector(float yaw, float pitch) {
        double yawRad = Math.toRadians(yaw);
        double pitchRad = Math.toRadians(pitch);
        return new Vector3f(
                (float) (Math.cos(yawRad) * Math.cos(pitchRad)),
                (float) Math.sin(pitchRad),
                (float) (Math.sin(yawRad) * Math.cos(pitchRad))).normalize();
    }

    // ===============================================================
    // Configuration
    // ===============================================================

    public void setAspectRatio(float aspectRatio) {
        this.aspectRatio = aspectRatio;
    }

    public float nearPlane() {
        return nearPlane;
    }

    public float farPlane() {
        return farPlane;
    }
}
