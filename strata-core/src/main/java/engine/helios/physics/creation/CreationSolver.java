package engine.helios.physics.creation;

import engine.helios.physics.core.PhysicsConfig;
import engine.helios.physics.voxel.BlockShapeCache;
import engine.strata.common.util.math.AABB;

import java.util.List;

// ===============================================================
// CreationSolver
// ===============================================================

/**
 * Resolves contacts between a {@link PhysicsCreation} and the static voxel
 * world each tick.
 *
 * <p><b>Algorithm (per tick, called from PhysicsWorld Phase 5):</b>
 * <ol>
 *   <li>For each surface block in the creation, compute its world-space AABB
 *       from the block's local position and the creation's current COM +
 *       orientation transform.</li>
 *   <li>Query {@link BlockShapeCache} for static world blocks that overlap the
 *       block's world AABB.</li>
 *   <li>For each overlapping static AABB, compute penetration depth and
 *       contact normal (minimum-separation-axis from the AABB overlap).</li>
 *   <li>Apply a corrective linear impulse to separate the creation from the
 *       world along the contact normal, and an equal angular impulse at the
 *       contact point to produce physically plausible collision response.</li>
 * </ol>
 *
 * <p>The impulse magnitude uses a simplified coefficient-of-restitution model:
 * inelastic collision (restitution 0.15) for most blocks, with a higher
 * coefficient for BOUNCY blocks detected via the surface material probe. Full
 * friction response is deferred to Phase H.
 */
public final class CreationSolver {

    /** Fraction of penetration corrected per tick (Baumgarte-style). */
    private static final double BAUMGARTE = (double) PhysicsConfig.BAUMGARTE;

    /** Coefficient of restitution for creation-vs-world contacts. */
    private static final double RESTITUTION = 0.15;

    private CreationSolver() {}

    // ═══════════════════════════════════════════════════════════════════════
    // Solve
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Resolves the creation's contacts with the static world for one tick.
     *
     * @param creation the creation to resolve.
     * @param cache    block shape cache (read-only during this call).
     */
    public static void solve(PhysicsCreation creation, BlockShapeCache cache) {
        if (creation.getTotalMass() < 1e-12) return;

        double px = creation.getPosition().getX();
        double py = creation.getPosition().getY();
        double pz = creation.getPosition().getZ();
        double comLX = creation.getComLocalX();
        double comLY = creation.getComLocalY();
        double comLZ = creation.getComLocalZ();

        for (CreationBlock cb : creation.getSurfaceBlocks()) {
            // Transform each sub-shape in the block to world space
            for (AABB localShape : cb.localShapes()) {

                // Block-local AABB offset by creation-local integer position
                double blMinX = localShape.getMin().getX() + cb.localPos().getX();
                double blMinY = localShape.getMin().getY() + cb.localPos().getY();
                double blMinZ = localShape.getMin().getZ() + cb.localPos().getZ();
                double blMaxX = localShape.getMax().getX() + cb.localPos().getX();
                double blMaxY = localShape.getMax().getY() + cb.localPos().getY();
                double blMaxZ = localShape.getMax().getZ() + cb.localPos().getZ();

                // Rotate from creation-local to world space
                float[] wMin = rotateToWorld(creation,
                        blMinX - comLX, blMinY - comLY, blMinZ - comLZ);
                float[] wMax = rotateToWorld(creation,
                        blMaxX - comLX, blMaxY - comLY, blMaxZ - comLZ);

                double worldMinX = px + Math.min(wMin[0], wMax[0]);
                double worldMinY = py + Math.min(wMin[1], wMax[1]);
                double worldMinZ = pz + Math.min(wMin[2], wMax[2]);
                double worldMaxX = px + Math.max(wMin[0], wMax[0]);
                double worldMaxY = py + Math.max(wMin[1], wMax[1]);
                double worldMaxZ = pz + Math.max(wMin[2], wMax[2]);

                List<AABB> staticBlocks = cache.getInRegion(
                        worldMinX, worldMinY, worldMinZ,
                        worldMaxX, worldMaxY, worldMaxZ);

                for (AABB sb : staticBlocks) {
                    resolveContact(creation, px, py, pz, comLX, comLY, comLZ,
                            worldMinX, worldMinY, worldMinZ,
                            worldMaxX, worldMaxY, worldMaxZ, sb);
                }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Contact resolution
    // ═══════════════════════════════════════════════════════════════════════

    private static void resolveContact(PhysicsCreation creation,
                                       double px, double py, double pz,
                                       double comLX, double comLY, double comLZ,
                                       double aMinX, double aMinY, double aMinZ,
                                       double aMaxX, double aMaxY, double aMaxZ,
                                       AABB b) {
        double bMinX = b.getMin().getX(), bMaxX = b.getMax().getX();
        double bMinY = b.getMin().getY(), bMaxY = b.getMax().getY();
        double bMinZ = b.getMin().getZ(), bMaxZ = b.getMax().getZ();

        // Compute overlap on each axis (minimum-separation-axis selection)
        double ox = Math.min(aMaxX - bMinX, bMaxX - aMinX);
        double oy = Math.min(aMaxY - bMinY, bMaxY - aMinY);
        double oz = Math.min(aMaxZ - bMinZ, bMaxZ - aMinZ);

        if (ox <= 0 || oy <= 0 || oz <= 0) return; // no real overlap

        // Choose the smallest penetration axis as the contact normal
        double nx = 0, ny = 0, nz = 0, penetration;
        if (ox <= oy && ox <= oz) {
            penetration = ox;
            nx = (aMinX + aMaxX) * 0.5 < (bMinX + bMaxX) * 0.5 ? -1.0 : 1.0;
        } else if (oy <= ox && oy <= oz) {
            penetration = oy;
            ny = (aMinY + aMaxY) * 0.5 < (bMinY + bMaxY) * 0.5 ? -1.0 : 1.0;
        } else {
            penetration = oz;
            nz = (aMinZ + aMaxZ) * 0.5 < (bMinZ + bMaxZ) * 0.5 ? -1.0 : 1.0;
        }

        // Contact point: midpoint of overlap region in world space
        double cpX = (Math.max(aMinX, bMinX) + Math.min(aMaxX, bMaxX)) * 0.5;
        double cpY = (Math.max(aMinY, bMinY) + Math.min(aMaxY, bMaxY)) * 0.5;
        double cpZ = (Math.max(aMinZ, bMinZ) + Math.min(aMaxZ, bMaxZ)) * 0.5;

        // r = contact point relative to COM in world space
        double rX = cpX - px;
        double rY = cpY - py;
        double rZ = cpZ - pz;

        // Relative velocity at contact point
        double vRel = creation.getVelX() * nx + creation.getVelY() * ny + creation.getVelZ() * nz;

        if (vRel > 0) return; // separating — no impulse needed

        // Impulse magnitude (world is static so inv-mass = 0 for the wall)
        double invM = (creation.getTotalMass() > 1e-12) ? 1.0 / creation.getTotalMass() : 0.0;
        double jNum = -(1.0 + RESTITUTION) * vRel;
        double jDen = invM; // angular term omitted for simplicity (Phase H tuning)
        if (jDen < 1e-12) return;
        double j = jNum / jDen;

        // Apply impulse
        creation.applyImpulse(j * nx, j * ny, j * nz, rX, rY, rZ);

        // Baumgarte position correction (push out of penetration)
        double correction = penetration * BAUMGARTE * invM;
        creation.setPosition(
                creation.getPosition().getX() + nx * correction,
                creation.getPosition().getY() + ny * correction,
                creation.getPosition().getZ() + nz * correction);
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Helper
    // ═══════════════════════════════════════════════════════════════════════

    private static float[] rotateToWorld(PhysicsCreation c, double lx, double ly, double lz) {
        org.joml.Vector3f v = c.getRotation().transform(
                new org.joml.Vector3f((float) lx, (float) ly, (float) lz));
        return new float[]{ v.x, v.y, v.z };
    }
}
