package engine.helios.physics.math;

// ===============================================================
// Manifold
// ===============================================================

/**
 * A contact manifold between two physics objects.
 *
 * <p>Produced by the narrow-phase {@code AABBOverlapTest} for discrete
 * body-vs-body contacts. Used by the constraint solver (Phase E) to compute
 * and apply corrective impulses. Not used by the {@code CharacterSolver} which
 * uses {@link SweepResult} instead.
 *
 * <p>The contact point is the world-space point of deepest penetration.
 * The normal points from object B toward object A (the direction that separates
 * A from B). The penetration depth is the overlap distance along the normal.
 */
public final class Manifold {

    // ═══════════════════════════════════════════════════════════════════════
    // Fields
    // ═══════════════════════════════════════════════════════════════════════

    /** World-space X of the contact point. */
    public final double contactX;
    /** World-space Y of the contact point. */
    public final double contactY;
    /** World-space Z of the contact point. */
    public final double contactZ;

    /** Normal pointing from B toward A (unit vector, X component). */
    public final float normalX;
    /** Normal pointing from B toward A (Y component). */
    public final float normalY;
    /** Normal pointing from B toward A (Z component). */
    public final float normalZ;

    /** Penetration depth along the normal, always positive. */
    public final float penetration;

    // ═══════════════════════════════════════════════════════════════════════
    // Construction
    // ═══════════════════════════════════════════════════════════════════════

    public Manifold(double contactX, double contactY, double contactZ,
                    float normalX, float normalY, float normalZ,
                    float penetration) {
        this.contactX    = contactX;
        this.contactY    = contactY;
        this.contactZ    = contactZ;
        this.normalX     = normalX;
        this.normalY     = normalY;
        this.normalZ     = normalZ;
        this.penetration = penetration;
    }
}
