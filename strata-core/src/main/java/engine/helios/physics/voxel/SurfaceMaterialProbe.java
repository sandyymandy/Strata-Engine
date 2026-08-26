package engine.helios.physics.voxel;

import engine.helios.physics.material.PhysicsMaterialType;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.world.World;
import engine.strata.common.world.block.Block;

import java.util.EnumMap;
import java.util.Map;

// ===============================================================
// SurfaceMaterialProbe
// ===============================================================

/**
 * Reads the {@link PhysicsMaterialType} of the block an entity is standing on.
 *
 * <p>Queried once per entity per tick after the character solver confirms the
 * entity is grounded. The result drives surface-specific physics effects:
 * friction rate, bounce restitution, and the input speed multiplier.
 *
 * <p><b>Five-ray footprint vote.</b> A single centre sample is unreliable on
 * block edges and corners — the footprint centre can hang over the empty space
 * past the edge and read air. Instead the footprint overload casts five short
 * downward rays (the centre plus the four corners), each reaching
 * {@link #PROBE_DEPTH} blocks down, and returns the material the most rays land
 * on. Rays that hit only air are ignored, so if the entity overhangs an edge
 * and most rays miss, the material is still taken from the minority of rays
 * that found a block.
 */
public final class SurfaceMaterialProbe {

    // ═══════════════════════════════════════════════════════════════════════
    // Tuning
    // ═══════════════════════════════════════════════════════════════════════

    /** Distance each ray travels straight down from the feet, in blocks. */
    private static final double PROBE_DEPTH = 0.6;

    /** Small offset below the exact feet plane where each ray starts, in blocks. */
    private static final double PROBE_START = 0.01;

    /**
     * Inward inset applied to the corner samples so they dodge exact
     * block-boundary floating-point error while staying near the true corner.
     */
    private static final double CORNER_INSET = 0.001;

    private SurfaceMaterialProbe() {}

    // ═══════════════════════════════════════════════════════════════════════
    // Probe
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Single-ray probe: the material of the first collidable block within
     * {@link #PROBE_DEPTH} straight below the point.
     *
     * @param feetX world X of the sample point.
     * @param feetY world Y of the entity's feet.
     * @param feetZ world Z of the sample point.
     * @param world the world to read from.
     * @return the surface material, or {@link PhysicsMaterialType#SOLID} if the
     *         ray hits only air.
     */
    public static PhysicsMaterialType probe(double feetX, double feetY, double feetZ,
                                            World world) {
        PhysicsMaterialType mat = rayDownMaterial(feetX, feetY, feetZ, world);
        return mat != null ? mat : PhysicsMaterialType.SOLID;
    }

    /**
     * Five-ray footprint probe. Casts a downward ray at the footprint centre
     * and each of the four corners and returns the material the most rays land
     * on.
     *
     * <p>Air hits are excluded from the vote: when the entity overhangs an edge
     * and the majority of rays miss, the result comes from the minority that
     * struck a block, so a foot resting on an ice ledge still reads ice rather
     * than the default. Ties favour the centre ray (counted first). If every
     * ray hits air, {@link PhysicsMaterialType#SOLID} is returned.
     *
     * @param feetX  world X of the footprint centre.
     * @param feetY  world Y of the entity's feet.
     * @param feetZ  world Z of the footprint centre.
     * @param halfW  footprint half-extent along X.
     * @param halfD  footprint half-extent along Z.
     * @param world  the world to read from.
     * @return the dominant supporting-surface material, or
     *         {@link PhysicsMaterialType#SOLID} if no ray found a block.
     */
    public static PhysicsMaterialType probe(double feetX, double feetY, double feetZ,
                                            double halfW, double halfD, World world) {
        double insetW = Math.max(0.0, halfW - CORNER_INSET);
        double insetD = Math.max(0.0, halfD - CORNER_INSET);

        // Centre first so it wins ties, then the four footprint corners.
        double[] xs = { feetX, feetX - insetW, feetX + insetW, feetX - insetW, feetX + insetW };
        double[] zs = { feetZ, feetZ - insetD, feetZ - insetD, feetZ + insetD, feetZ + insetD };

        Map<PhysicsMaterialType, Integer> votes = new EnumMap<>(PhysicsMaterialType.class);
        PhysicsMaterialType best = null;
        int bestCount = 0;

        for (int i = 0; i < xs.length; i++) {
            PhysicsMaterialType m = rayDownMaterial(xs[i], feetY, zs[i], world);
            if (m == null) {
                continue; // ray hit only air — excluded from the vote
            }
            int count = votes.merge(m, 1, Integer::sum);
            if (count > bestCount) {
                bestCount = count;
                best = m;
            }
        }

        return best != null ? best : PhysicsMaterialType.SOLID;
    }

    // ═══════════════════════════════════════════════════════════════════════
    // Internal
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Casts a ray straight down from just below {@code feetY} for
     * {@link #PROBE_DEPTH} blocks and returns the material of the first
     * collidable block it enters.
     *
     * <p>Because the depth is under one block, the ray spans at most two voxel
     * cells; each is checked top-down so the highest supporting surface wins.
     *
     * @return the block's physics material, or {@code null} if the ray passes
     *         only through air, unknown, or non-collidable blocks.
     */
    private static PhysicsMaterialType rayDownMaterial(double x, double feetY, double z, World world) {
        int cellX      = (int) Math.floor(x);
        int cellZ      = (int) Math.floor(z);
        int topCellY   = (int) Math.floor(feetY - PROBE_START);
        int bottomCellY = (int) Math.floor(feetY - PROBE_DEPTH);

        for (int cellY = topCellY; cellY >= bottomCellY; cellY--) {
            short blockId = world.getBlockId(new BlockPos(cellX, cellY, cellZ));
            if (blockId == 0) {
                continue;
            }
            Block block = BlockRegistry.getByNumericId(blockId);
            if (block == null || !block.isCollidable()) {
                continue;
            }
            return block.getPhysicsMaterial();
        }
        return null;
    }
}
