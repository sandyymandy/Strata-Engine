package engine.strata.core.dev;

import engine.strata.core.input.InputSystem;
import engine.strata.core.input.Keybinds;
import engine.helios.rendering.camera.CameraView;
import org.joml.Matrix4f;
import org.joml.Vector3f;

// ===============================================================
// FlyCamera
// ===============================================================

/**
 * A free-fly spectator camera driven by the keybind and mouse-look input layer.
 *
 * <p>Movement is WASD in the camera's horizontal plane with vertical rise/fall,
 * a speed boost while the fast bind is held, and mouse-look yaw/pitch with the
 * pitch clamped just short of vertical to avoid gimbal flip. The camera exposes
 * an immutable {@link CameraView} snapshot each frame built with a Vulkan-correct
 * projection (Y flipped, {@code [0,1]} depth).
 *
 * <p>Position advances per fixed tick for frame-rate-independent motion, while
 * look advances per frame for zero-latency response &mdash; mirroring the
 * frame/tick split the input layer already tracks.
 */
public final class FlyCamera {

    private final InputSystem input;

    private final Vector3f position = new Vector3f(0.0f, 96.0f, 0.0f);
    private float yaw = -90.0f;
    private float pitch = -20.0f;

    private float moveSpeed = 24.0f;
    private float boostMultiplier = 4.0f;
    private float mouseSensitivity = 0.1f;

    private float aspectRatio = 16.0f / 9.0f;

    private final float[] mouseDelta = new float[2];

    // ===============================================================
    // Construction
    // ===============================================================

    public FlyCamera(InputSystem input) {
        this.input = input;
    }

    // ===============================================================
    // Update
    // ===============================================================

    /**
     * Advances position from held movement binds at the fixed tick rate.
     *
     * @param tickSeconds the fixed timestep in seconds.
     */
    public void onTick(float tickSeconds) {
        float speed = moveSpeed * tickSeconds;
        if (Keybinds.FAST.isPressedTick()) {
            speed *= boostMultiplier;
        }

        Vector3f forward = forwardVector();
        Vector3f right = new Vector3f(forward).cross(0.0f, 1.0f, 0.0f).normalize();

        if (Keybinds.FORWARD.isPressedTick()) position.fma(speed, forward);
        if (Keybinds.BACKWARD.isPressedTick()) position.fma(-speed, forward);
        if (Keybinds.RIGHT.isPressedTick()) position.fma(speed, right);
        if (Keybinds.LEFT.isPressedTick()) position.fma(-speed, right);
        if (Keybinds.UP.isPressedTick()) position.y += speed;
        if (Keybinds.DOWN.isPressedTick()) position.y -= speed;
    }

    /**
     * Advances look from accumulated mouse movement, once per frame, when the
     * cursor is captured.
     */
    public void onFrame() {
        if (!input.isCursorCaptured()) {
            input.consumeMouseDelta(mouseDelta);
            return;
        }
        input.consumeMouseDelta(mouseDelta);
        yaw += mouseDelta[0] * mouseSensitivity;
        pitch -= mouseDelta[1] * mouseSensitivity;
        pitch = Math.max(-89.0f, Math.min(89.0f, pitch));
    }

    // ===============================================================
    // View Construction
    // ===============================================================

    /**
     * Builds the immutable camera view for the current frame.
     *
     * @return a {@link CameraView} snapshot.
     */
    public CameraView view() {
        Vector3f forward = forwardVector();
        Vector3f target = new Vector3f(position).add(forward);

        Matrix4f projection = new Matrix4f()
                .perspective((float) Math.toRadians(70.0f), aspectRatio, 0.1f, 1000.0f, true);
        projection.m11(projection.m11() * -1.0f);

        Matrix4f view = new Matrix4f()
                .lookAt(position, target, new Vector3f(0.0f, 1.0f, 0.0f));

        return new CameraView(projection, view, position, 0.1f, 1000.0f);
    }

    private Vector3f forwardVector() {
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

    public Vector3f position() {
        return position;
    }

    public void setMoveSpeed(float moveSpeed) {
        this.moveSpeed = moveSpeed;
    }
}
