package engine.strata.client.render.lod;

import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.world.chunk.SectionPos;

import java.util.function.IntUnaryOperator;

// ===============================================================
// Mipper
// ===============================================================

/**
 * Produces a coarser LOD section by <em>mipping</em> the level below it, rather
 * than re-sampling the world at reduced resolution.
 *
 * <p>A level-{@code L+1} section is one {@link SectionPos#SIZE}-cubed voxel grid
 * covering twice the extent of its children, so every parent voxel corresponds to
 * a {@code 2×2×2} group of the finer level's voxels &mdash; and the finer level
 * across the parent's whole extent is exactly the parent's eight children tiled
 * into a {@code 64³} space. Mipping therefore reduces each such group of eight
 * source voxels to a single representative block id.
 *
 * <p>The representative is the <strong>non-air block with the highest opacity</strong>,
 * so distant terrain keeps a solid silhouette instead of dissolving into holes; a
 * group that is entirely air stays air. Ties on opacity are broken by frequency
 * (the block covering more of the group wins) and then by the lower block id, so
 * the result is fully deterministic and unit-testable. This mirrors the mipping
 * rule described for the LOD pyramid in the Voxy integration plan.
 *
 * <p>Opacity here is a coarse rank derived from the block table &mdash; a full
 * cube outranks a partial/transparent block, which outranks air &mdash; because
 * that is all the silhouette-preservation rule needs. The rank per block id is
 * cached, so a whole-section mip does not re-query the registry per voxel.
 *
 * <p>Stateless apart from the opacity cache and the reusable gather scratch, and
 * intended to run on the generation worker (never the render thread).
 */
public final class Mipper {

    /** Opacity rank of an air voxel: always loses to any real block. */
    private static final int AIR_OPACITY = -1;

    /** Voxels per section along one axis; a parent voxel maps to a {@code 2×2×2} group. */
    private static final int S = SectionPos.SIZE;

    /** Voxels per section layer, matching {@link engine.strata.common.world.chunk.Chunk} block indexing. */
    private static final int AREA = S * S;

    private final short airId;
    private final IntUnaryOperator opacityOf;

    /** Reused eight-element gather buffer for one parent voxel's source group. */
    private final short[] group = new short[8];

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates a mipper backed by the block registry: opacity is {@code 1} for a
     * full cube, {@code 0} for any other real block, and air is distinguished by
     * {@link BlockRegistry#AIR}.
     */
    public Mipper() {
        this(BlockRegistry.AIR.getNumericId(), Mipper::registryOpacity);
    }

    /**
     * Creates a mipper with an explicit air id and opacity ranking. Exposed for
     * unit testing the representative-selection rule without a live registry.
     *
     * @param airId    the block id treated as empty.
     * @param opacityOf maps a block id to a non-negative opacity rank; higher wins.
     */
    public Mipper(short airId, IntUnaryOperator opacityOf) {
        this.airId = airId;
        this.opacityOf = opacityOf;
    }

    private static int registryOpacity(int blockId) {
        return BlockRegistry.getByNumericId((short) blockId).isFullBlock() ? 1 : 0;
    }

    // ===============================================================
    // Section Mipping
    // ===============================================================

    /**
     * Mips eight child block-id volumes into one parent volume one level coarser.
     *
     * <p>Each child is a {@link SectionPos#SIZE}-cubed {@code short[]} indexed as
     * {@code (y·AREA) + (z·SIZE) + x} (the chunk block layout), or {@code null} to
     * denote an all-air child. Child slots follow {@link SectionPos#childIndex()}:
     * low bit X, then Y, then Z. The returned parent volume uses the same indexing.
     *
     * @param children the eight child volumes, indexed by child slot; {@code null}
     *                 entries are treated as pure air.
     * @return the parent's {@code 32³} block-id volume, or {@code null} if every
     *         mipped voxel is air (the caller records the parent as empty).
     */
    public short[] mipSection(short[][] children) {
        if (children.length != 8) {
            throw new IllegalArgumentException("Expected 8 child volumes, got " + children.length);
        }
        short[] parent = new short[S * S * S];
        boolean anySolid = false;

        for (int py = 0; py < S; py++) {
            for (int pz = 0; pz < S; pz++) {
                for (int px = 0; px < S; px++) {
                    gatherGroup(children, px, py, pz);
                    short rep = pickRepresentative(group, airId, opacityOf);
                    if (rep != airId) {
                        anySolid = true;
                    }
                    parent[(py * AREA) + (pz * S) + px] = rep;
                }
            }
        }
        return anySolid ? parent : null;
    }

    /**
     * Fills {@link #group} with the eight finer-level voxels underlying parent
     * voxel {@code (px, py, pz)}. The finer level spans {@code [0, 64)} per axis
     * across the eight children, so source coordinate {@code c} lies in child
     * {@code c >> 5} on that axis at local coordinate {@code c & 31}.
     */
    private void gatherGroup(short[][] children, int px, int py, int pz) {
        int i = 0;
        for (int dz = 0; dz < 2; dz++) {
            for (int dy = 0; dy < 2; dy++) {
                for (int dx = 0; dx < 2; dx++) {
                    int cx = (px << 1) | dx;
                    int cy = (py << 1) | dy;
                    int cz = (pz << 1) | dz;
                    int childIndex = (cx >> 5) | ((cy >> 5) << 1) | ((cz >> 5) << 2);
                    short[] child = children[childIndex];
                    if (child == null) {
                        group[i++] = airId;
                    } else {
                        int lx = cx & (S - 1);
                        int ly = cy & (S - 1);
                        int lz = cz & (S - 1);
                        group[i++] = child[(ly * AREA) + (lz * S) + lx];
                    }
                }
            }
        }
    }

    // ===============================================================
    // Representative Selection
    // ===============================================================

    /**
     * Picks the representative block for a {@code 2×2×2} group: the non-air block
     * of highest opacity, ties broken by frequency and then the lower block id.
     * Returns air only when the whole group is air. Pure and deterministic, so it
     * is the unit-tested core of the mipper.
     *
     * @param group     the eight source block ids (order is irrelevant to the result).
     * @param airId     the block id treated as empty.
     * @param opacityOf maps a block id to its opacity rank.
     * @return the representative block id.
     */
    public static short pickRepresentative(short[] group, short airId, IntUnaryOperator opacityOf) {
        int maxOpacity = AIR_OPACITY;
        for (short v : group) {
            if (v != airId) {
                maxOpacity = Math.max(maxOpacity, opacityOf.applyAsInt(v & 0xFFFF));
            }
        }
        if (maxOpacity == AIR_OPACITY) {
            return airId;
        }

        short best = airId;
        int bestCount = -1;
        for (short candidate : group) {
            if (candidate == airId || opacityOf.applyAsInt(candidate & 0xFFFF) != maxOpacity) {
                continue;
            }
            int count = 0;
            for (short v : group) {
                if (v == candidate) {
                    count++;
                }
            }
            if (count > bestCount
                    || (count == bestCount && (candidate & 0xFFFF) < (best & 0xFFFF))) {
                best = candidate;
                bestCount = count;
            }
        }
        return best;
    }
}
