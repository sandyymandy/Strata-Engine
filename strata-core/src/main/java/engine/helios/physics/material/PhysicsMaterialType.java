package engine.helios.physics.material;

// ===============================================================
// PhysicsMaterialType
// ===============================================================

/**
 * The set of surface physics behaviours a block exposes to the custom
 * physics engine.
 *
 * <p>Every collidable block resolves to exactly one material type. The type
 * supplies three values consumed by the physics engine at contact time:
 * <ul>
 *   <li><b>friction</b> — how quickly horizontal velocity bleeds off while an
 *       entity or dynamic body rests on this surface.</li>
 *   <li><b>restitution</b> — the fraction of vertical impact velocity returned
 *       upward on bounce (0 = no bounce, 1 = perfectly elastic).</li>
 *   <li><b>speedMultiplier</b> — a cap applied to movement input on this surface
 *       (1.0 = no change; &lt;1.0 = slower, as on honey).</li>
 * </ul>
 *
 * <p>Values are dimensionless and clamped to physically sensible ranges.
 * They are per-second/dimensionless quantities, so they are independent of the
 * engine's fixed tick rate.
 */
public enum PhysicsMaterialType {

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The default surface: standard friction, no bounce, full speed.
     * Applied to stone, dirt, and any block that does not opt into a
     * special material.
     */
    SOLID(0.60f, 0.00f, 1.00f),

    /**
     * A near-frictionless surface. Entities retain almost all horizontal
     * momentum and take far longer to stop — the classic ice-skating feel.
     */
    ICE(0.02f, 0.00f, 1.00f),

    /**
     * A thick, sticky surface. High friction and a speed cap bleed momentum
     * aggressively and limit how fast entities can move through it, producing
     * the sensation of wading through honey.
     */
    HONEY(0.95f, 0.00f, 0.35f),

    /**
     * A springy surface that returns most impact energy, launching entities
     * upward after a fall (trampoline / slime behaviour).
     */
    BOUNCY(0.50f, 0.85f, 1.00f),

    /**
     * A rough, grippy surface with elevated friction and no bounce. Entities
     * stop quickly and resist sliding on slopes.
     */
    ROUGH(0.98f, 0.00f, 1.00f);

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    private final float friction;
    private final float restitution;
    private final float speedMultiplier;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    PhysicsMaterialType(float friction, float restitution, float speedMultiplier) {
        this.friction        = clamp01(friction);
        this.restitution     = clamp01(restitution);
        this.speedMultiplier = Math.max(0.0f, speedMultiplier);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Accessors
    // ═══════════════════════════════════════════════════════════════════════

    /** @return friction coefficient in [0, 1] — higher = more grip. */
    public float friction() {
        return friction;
    }

    /** @return restitution (bounciness) in [0, 1] — higher = more bounce. */
    public float restitution() {
        return restitution;
    }

    /** @return multiplier applied to movement input speed on this surface. */
    public float speedMultiplier() {
        return speedMultiplier;
    }

    /** @return {@code true} if this surface has meaningful bounce. */
    public boolean isBouncy() {
        return restitution > 0.1f;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    private static float clamp01(float v) {
        return Math.max(0.0f, Math.min(1.0f, v));
    }
}
