package engine.helios.physics.entity;

import engine.helios.physics.material.PhysicsMaterialType;

// ===============================================================
// GroundContact
// ===============================================================

/**
 * The result of the downward ground probe run by {@link CharacterSolver}
 * after each sweep step.
 *
 * <p>Carried by {@link EntityBody} and read by entity logic and the surface
 * effect applier. Replaced every tick so it always reflects the current
 * physics step.
 */
public final class GroundContact {

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /** Sentinel used when the entity is airborne. */
    public static final GroundContact NONE =
            new GroundContact(false, PhysicsMaterialType.SOLID, 0.0);

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    /** {@code true} if the entity is resting on a solid surface this tick. */
    public final boolean grounded;

    /** The physics material of the block the entity is standing on. */
    public final PhysicsMaterialType material;

    /**
     * The world-Y of the surface the entity is resting on. Used by step-up
     * logic to verify a ledge height before committing the step.
     */
    public final double surfaceY;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public GroundContact(boolean grounded, PhysicsMaterialType material, double surfaceY) {
        this.grounded  = grounded;
        this.material  = material;
        this.surfaceY  = surfaceY;
    }
}
