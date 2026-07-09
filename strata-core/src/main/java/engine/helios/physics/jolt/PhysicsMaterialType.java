package engine.helios.physics.jolt;

// ===============================================================
// PhysicsMaterialType
// ===============================================================

/**
 * The set of surface physics behaviours a block can expose to the Jolt
 * simulation.
 *
 * <p>Every block resolves to exactly one material type, which supplies the two
 * quantities Jolt combines at each contact &mdash; {@code friction} and
 * {@code restitution} &mdash; plus an optional {@code linearDamping} override the
 * character controller applies while it is standing on, or submerged in, blocks
 * of that type. Damping is what gives {@link #HONEY} its "wading through
 * treacle" feel and {@link #ICE} its long, low-friction glide; the base
 * {@link #SOLID} type leaves damping untouched.
 *
 * <p>Values are deliberately dimensionless and clamped to the ranges Jolt
 * expects: friction and restitution in {@code [0, 1]}. They are tuned for a
 * 40&nbsp;TPS fixed step and a block grid measured in metres, matching the rest
 * of the engine.
 *
 * <p>The enum is the single source of truth: {@code Block} carries a reference
 * to one of these constants, {@link BlockBodyFactory} reads the friction and
 * restitution when it bakes a chunk's static bodies, and
 * {@link CharacterController} reads {@link #linearDamping()} and
 * {@link #speedMultiplier()} when the entity is supported by a block of this
 * type.
 */
public enum PhysicsMaterialType {

    // ═══════════════════════════════════════════════════════════════════════
    // Constants
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * The default surface: ordinary friction, no bounce, no damping override.
     * Applied to stone, dirt, and anything that does not opt into a special
     * material.
     */
    SOLID(0.6f, 0.0f, -1.0f, 1.0f),

    /**
     * A near-frictionless surface. The character keeps almost all of its
     * horizontal momentum, so it slides and takes far longer to stop &mdash; the
     * classic ice-skating feel.
     */
    ICE(0.02f, 0.0f, -1.0f, 1.0f),

    /**
     * A thick, sticky surface. High friction plus heavy linear damping bleed off
     * momentum aggressively, and the speed multiplier caps how fast the entity
     * can move through it, producing the sensation of wading through honey.
     */
    HONEY(0.95f, 0.0f, 8.0f, 0.35f),

    /**
     * A springy surface that returns most of the impact energy, launching the
     * entity back up after a fall (trampoline / slime behaviour).
     */
    BOUNCY(0.5f, 0.85f, -1.0f, 1.0f),

    /**
     * A rough, grippy surface with elevated friction and no bounce &mdash; useful
     * for climbable or "sticky-foot" blocks that should resist sliding.
     */
    ROUGH(0.98f, 0.0f, -1.0f, 1.0f);

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    private final float friction;
    private final float restitution;
    private final float linearDamping;
    private final float speedMultiplier;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * @param friction        the Jolt friction coefficient in {@code [0, 1]}.
     * @param restitution     the Jolt restitution (bounciness) in {@code [0, 1]}.
     * @param linearDamping   the linear-damping override applied to a supported
     *                        character, or a negative value to leave the
     *                        character's default damping untouched.
     * @param speedMultiplier a multiplier applied to the character's target
     *                        horizontal speed while supported by this material;
     *                        {@code 1.0} for no change.
     */
    PhysicsMaterialType(float friction, float restitution,
                        float linearDamping, float speedMultiplier) {
        this.friction = clamp01(friction);
        this.restitution = clamp01(restitution);
        this.linearDamping = linearDamping;
        this.speedMultiplier = Math.max(0.0f, speedMultiplier);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Access
    // ═══════════════════════════════════════════════════════════════════════

    /** @return the Jolt friction coefficient for this material, in {@code [0, 1]}. */
    public float friction() {
        return friction;
    }

    /** @return the Jolt restitution (bounciness) for this material, in {@code [0, 1]}. */
    public float restitution() {
        return restitution;
    }

    /**
     * @return the linear-damping override for a character supported by this
     *         material, or a negative value if the character's default damping
     *         should be used unchanged.
     */
    public float linearDamping() {
        return linearDamping;
    }

    /** @return {@code true} if {@link #linearDamping()} should override the default. */
    public boolean overridesDamping() {
        return linearDamping >= 0.0f;
    }

    /**
     * @return the multiplier applied to a supported character's target
     *         horizontal speed; {@code 1.0} leaves the speed unchanged.
     */
    public float speedMultiplier() {
        return speedMultiplier;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════════════════

    private static float clamp01(float value) {
        if (value < 0.0f) {
            return 0.0f;
        }
        return Math.min(value, 1.0f);
    }
}
