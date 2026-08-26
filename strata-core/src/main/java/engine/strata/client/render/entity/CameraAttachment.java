package engine.strata.client.render.entity;

import engine.strata.client.render.entity.model.EntityRig;
import org.joml.Vector3f;

// ===============================================================
// CameraAttachment
// ===============================================================

/**
 * Everything the local player's model has to say about where the camera goes.
 *
 * <p>One object rather than three arguments, so that a model gaining a say in
 * something the camera does is a field here and not another parameter threaded
 * through {@code drawFrame}. Owned and refilled by {@link EntityRenderStage}
 * each frame; the camera reads it and never keeps it.
 *
 * <p>The offset is one frame old. The camera is placed before the entity stage
 * poses, so the pose that answers this question does not exist yet &mdash; see
 * the architecture document's first-person section. It is measured relative to
 * the entity's position, which <em>is</em> current, so what lags is the
 * animated part alone.
 */
public final class CameraAttachment {

    private final Vector3f offset = new Vector3f();
    private EntityRig.CameraAnchoring anchoring = EntityRig.CameraAnchoring.NONE;
    private float thirdPersonDistance = EntityRig.DEFAULT.thirdPersonDistance();

    /**
     * Returns this frame's offset from the entity's position, in world axes and
     * blocks.
     *
     * <p>What it is an offset <em>from</em> depends on {@link #anchoring}: under
     * {@link EntityRig.CameraAnchoring#BONE} it is the whole eye position and
     * replaces the entity's eye height, and under
     * {@link EntityRig.CameraAnchoring#DISPLACEMENT} it is added to it.
     *
     * @return the live offset; do not mutate.
     */
    public Vector3f offset() {
        return offset;
    }

    /** @return how the offset is to be applied, or {@code NONE} to ignore it. */
    public EntityRig.CameraAnchoring anchoring() {
        return anchoring;
    }

    /** @return how far behind the entity third person sits, before wall clipping. */
    public float thirdPersonDistance() {
        return thirdPersonDistance;
    }

    /** Sets this frame's values. Called by the entity stage only. */
    void set(EntityRig.CameraAnchoring anchoring, float x, float y, float z,
             float thirdPersonDistance) {
        this.anchoring = anchoring;
        this.offset.set(x, y, z);
        this.thirdPersonDistance = thirdPersonDistance;
    }

    /**
     * Says the model has nothing to contribute, so the camera falls back to the
     * entity's own eye height and the default pull-back.
     */
    void clear() {
        this.anchoring = EntityRig.CameraAnchoring.NONE;
        this.offset.zero();
        this.thirdPersonDistance = EntityRig.DEFAULT.thirdPersonDistance();
    }
}
