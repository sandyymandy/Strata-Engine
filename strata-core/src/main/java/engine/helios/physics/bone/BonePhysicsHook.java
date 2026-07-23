package engine.helios.physics.bone;

// ===============================================================
// BonePhysicsHook
// ===============================================================

/**
 * Marker interface reserving the System 5 bone/skeletal physics slot.
 *
 * <p><b>DEFERRED — do not implement yet.</b> This interface will be filled in
 * during the entity rendering overhaul when skeletal bone data is available.
 * Implementations will apply per-bone simulation (hair, jiggle, cloth)
 * to individual bones of a character model without requiring changes to the
 * core physics pipeline.
 *
 * <p>{@link engine.helios.physics.entity.EntityBody} holds a nullable
 * {@code List<BonePhysicsHook>} that is always {@code null} until the
 * rendering overhaul populates it. No other part of the engine references
 * this field.
 */
public interface BonePhysicsHook {

    /**
     * Applies one tick of physics simulation to a single skeleton bone.
     *
     * @param boneName     the name of the affected bone.
     * @param boneWorldX   world X of the bone's attach point.
     * @param boneWorldY   world Y of the bone's attach point.
     * @param boneWorldZ   world Z of the bone's attach point.
     * @param dt           fixed timestep in seconds.
     */
    void applyToBone(String boneName,
                     double boneWorldX, double boneWorldY, double boneWorldZ,
                     float dt);
}
