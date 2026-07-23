package engine.helios.physics.creation;

// ===============================================================
// CreationForceApplicator
// ===============================================================

/**
 * Applied to a specific block in a {@link PhysicsCreation} to inject forces
 * each tick — thrust engines, propellers, fans, rockets.
 *
 * <p>Implementations return a force vector in the creation's <em>local</em>
 * space. {@link PhysicsCreation} rotates it to world space before integration.
 * Torque is computed automatically from the force and the block's offset from
 * the creation's centre of mass, so thrusters off-centre naturally yaw the
 * vehicle.
 *
 * <p>Register applicators via
 * {@link PhysicsCreation#addForceApplicator(CreationBlock, CreationForceApplicator)}.
 * They run during Phase 0 of the step pipeline (input gather).
 */
@FunctionalInterface
public interface CreationForceApplicator {

    /**
     * Computes the force to apply this tick.
     *
     * @param block    the block this applicator is attached to.
     * @param creation the owning physics creation.
     * @param dt       the fixed timestep in seconds.
     * @return force vector in creation-local space (X, Y, Z components
     *         stored as a three-element {@code double[]} for zero-allocation
     *         hot-path usage).
     */
    double[] computeForce(CreationBlock block, PhysicsCreation creation, float dt);
}
