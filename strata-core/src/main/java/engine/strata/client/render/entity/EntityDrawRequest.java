package engine.strata.client.render.entity;

import engine.strata.client.render.entity.model.EntityAsset;
import org.joml.Matrix4f;

// ===============================================================
// EntityDrawRequest
// ===============================================================

/**
 * One entity that will be drawn this frame, and where.
 *
 * <p>The output of {@link EntitySelection} and the input to submission, which is
 * the seam that keeps the decision testable: a test asserts on these records
 * rather than on what reached the GPU.
 *
 * <p>Position is carried as plain numbers rather than a finished matrix so that
 * a failing test reads as "drawn at 4.5 instead of 4.0" rather than as a
 * disagreement between sixteen floats.
 *
 * @param entityId the entity this draws.
 * @param asset    the loaded model to draw.
 * @param x        world X, interpolated, in blocks.
 * @param y        world Y, interpolated, in blocks.
 * @param z        world Z, interpolated, in blocks.
 * @param yaw         body yaw, in degrees.
 * @param headYawLead how far the head leads the body, in degrees.
 * @param headPitch   how far up or down the entity is looking, in degrees.
 * @param localPlayer whether this is the entity the camera is attached to, in any
 *                    camera mode. It is what carries the camera, so its pose is read
 *                    whether or not the player can see it.
 * @param firstPerson whether that camera is inside its own head, which is drawn
 *                    without the subtree the camera sits in.
 */
public record EntityDrawRequest(
        int entityId,
        EntityAsset asset,
        double x,
        double y,
        double z,
        float yaw,
        float headYawLead,
        float headPitch,
        boolean localPlayer,
        boolean firstPerson) {

    /**
     * Builds the model-to-world transform for this entity.
     *
     * <p>Yaw is negated because the engine measures it clockwise from north the
     * way a compass does, while a rotation about {@code +Y} turns the other way.
     * Getting this backwards leaves a model that faces exactly the wrong
     * direction whenever it is not facing straight ahead, which is easy to miss
     * on something symmetrical and obvious on something that is not.
     *
     * @param out the matrix to write into, reused across entities and frames.
     * @return {@code out}.
     */
    public Matrix4f transform(Matrix4f out) {
        return out.identity()
                .translate((float) x, (float) y, (float) z)
                .rotateY((float) Math.toRadians(-yaw));
    }
}
