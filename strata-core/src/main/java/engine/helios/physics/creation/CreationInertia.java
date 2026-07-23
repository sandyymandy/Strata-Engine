package engine.helios.physics.creation;

import java.util.List;

// ===============================================================
// CreationInertia
// ===============================================================

/**
 * Computes the inertia tensor for a {@link PhysicsCreation} from its block set.
 *
 * <p>Uses the <b>parallel-axis theorem</b>: for each block at offset
 * {@code r = (rx, ry, rz)} from the centre of mass with mass {@code m},
 * its contribution is
 * {@code I_block = m * (|r|² · I₃ − outer(r, r))}.
 *
 * <p>For a creation made entirely of uniformly-sized blocks the tensor is
 * approximately diagonal, so we compute only the three principal moments
 * {@code (Ixx, Iyy, Izz)} and ignore off-diagonal products of inertia. This
 * approximation holds well for compact vehicles; thin "wing" shapes may need
 * the full tensor in Phase H.
 *
 * <p>The inverse moments are precomputed for integration efficiency.
 */
public final class CreationInertia {

    // ═══════════════════════════════════════════════════════════════════════
    // Results (set by compute())
    // ═══════════════════════════════════════════════════════════════════════

    /** Principal moment of inertia about the X axis (kg·block²). */
    public double ixx;
    /** Principal moment of inertia about the Y axis (kg·block²). */
    public double iyy;
    /** Principal moment of inertia about the Z axis (kg·block²). */
    public double izz;

    /** Inverse of {@link #ixx}; 0 if {@link #ixx} is zero. */
    public double invIxx;
    /** Inverse of {@link #iyy}; 0 if {@link #iyy} is zero. */
    public double invIyy;
    /** Inverse of {@link #izz}; 0 if {@link #izz} is zero. */
    public double invIzz;

    // ═══════════════════════════════════════════════════════════════════════
    // Computation
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * (Re)computes the inertia tensor from the given block set and the already-
     * computed centre of mass in creation-local space.
     *
     * @param blocks    all blocks in the creation.
     * @param comLocalX X of the creation's centre of mass in block-grid space.
     * @param comLocalY Y.
     * @param comLocalZ Z.
     */
    public void compute(List<CreationBlock> blocks,
                        double comLocalX, double comLocalY, double comLocalZ) {
        ixx = iyy = izz = 0.0;

        for (CreationBlock cb : blocks) {
            double m  = cb.mass();
            double rx = cb.localPos().getX() + 0.5 - comLocalX;
            double ry = cb.localPos().getY() + 0.5 - comLocalY;
            double rz = cb.localPos().getZ() + 0.5 - comLocalZ;

            /*
             * Diagonal elements of the parallel-axis contribution:
             *   Ixx += m * (ry² + rz²)
             *   Iyy += m * (rx² + rz²)
             *   Izz += m * (rx² + ry²)
             */
            ixx += m * (ry*ry + rz*rz);
            iyy += m * (rx*rx + rz*rz);
            izz += m * (rx*rx + ry*ry);
        }

        invIxx = (ixx > 1e-12) ? 1.0 / ixx : 0.0;
        invIyy = (iyy > 1e-12) ? 1.0 / iyy : 0.0;
        invIzz = (izz > 1e-12) ? 1.0 / izz : 0.0;
    }
}
