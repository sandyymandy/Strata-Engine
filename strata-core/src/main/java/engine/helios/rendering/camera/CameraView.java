package engine.helios.rendering.camera;

import org.joml.Matrix4f;
import org.joml.Vector3f;

// ===============================================================
// CameraView
// ===============================================================

/**
 * Immutable snapshot of the camera for a single frame.
 *
 * <p>Helios consumes only this API-agnostic view; it never reaches back into
 * Strata's game-side camera. Strata Core builds one per frame from whatever
 * camera implementation it owns and hands it to the render engine.
 *
 * <p>Matrices are expected in Vulkan clip-space conventions (Y pointing down in
 * NDC, depth range {@code [0,1]}). The stored values are defensive copies so a
 * caller mutating its own camera mid-frame cannot corrupt an in-flight upload.
 *
 * @param projection the projection matrix (Vulkan clip space).
 * @param view       the world-to-view matrix.
 * @param position   the camera world-space position (for view-dependent PBR terms).
 * @param nearPlane  the near clip distance.
 * @param farPlane   the far clip distance.
 */
public record CameraView(
        Matrix4f projection,
        Matrix4f view,
        Vector3f position,
        float nearPlane,
        float farPlane
) {

    public CameraView {
        projection = new Matrix4f(projection);
        view = new Matrix4f(view);
        position = new Vector3f(position);
    }

    /**
     * Computes the combined view-projection matrix into {@code dest}.
     *
     * @param dest destination matrix (so hot paths avoid per-call allocation).
     * @return {@code dest} holding {@code projection * view}.
     */
    public Matrix4f viewProjection(Matrix4f dest) {
        return dest.set(projection).mul(view);
    }
}
