package engine.strata.common.world.block.model;

import org.joml.Vector3f;

import java.util.EnumMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// ===============================================================
// BlockModelRotation
// ===============================================================

/**
 * Produces a rotated copy of a resolved {@link BlockModel}.
 *
 * <p>What lets one authored model serve every orientation of a block. A stair is
 * modelled once facing north; its east, south and west variants are that same
 * model turned 90, 180 and 270 degrees. Without this each facing would need its
 * own model file, and any change to the shape would have to be repeated across
 * all of them.
 *
 * <p>Rotation is applied as whole quarter turns, composed one step at a time.
 * Quarter turns keep an axis-aligned box axis-aligned, so an element stays a
 * cuboid and the mesher needs no new geometry path; arbitrary angles would not,
 * and are deliberately not supported here.
 *
 * <p>Face UVs are carried through unchanged, matching the un-locked behaviour of
 * comparable formats: a rotated model's texture turns with it. A future
 * {@code uvlock} option would compensate on the faces perpendicular to the axis.
 */
public final class BlockModelRotation {

    private BlockModelRotation() {}

    /**
     * Rotates a model by whole quarter turns.
     *
     * @param model the resolved model to rotate.
     * @param xDegrees rotation about the X axis; must be a multiple of 90.
     * @param yDegrees rotation about the Y axis; must be a multiple of 90.
     * @return the rotated model, or {@code model} itself when both angles are zero.
     */
    public static BlockModel rotate(BlockModel model, int xDegrees, int yDegrees) {
        int xSteps = quarterTurns(xDegrees, "x");
        int ySteps = quarterTurns(yDegrees, "y");

        if (xSteps == 0 && ySteps == 0) {
            return model;
        }

        List<BlockModel.Element> elements = new ArrayList<>(model.getElements());
        for (int i = 0; i < xSteps; i++) {
            elements = mapElements(elements, BlockModelRotation::rotateElementX90);
        }
        for (int i = 0; i < ySteps; i++) {
            elements = mapElements(elements, BlockModelRotation::rotateElementY90);
        }

        return new BlockModel(
                model.getId(), model.getParentId(), elements,
                model.getMaterials(), model.getMaterialAliases(),
                model.getMaterialsRef(), model.isResolved());
    }

    /**
     * Converts an angle to a count of quarter turns.
     *
     * @throws IllegalArgumentException for anything that is not a multiple of 90,
     *         since a partial turn would leave elements no longer axis-aligned.
     */
    private static int quarterTurns(int degrees, String axis) {
        if (degrees % 90 != 0) {
            throw new IllegalArgumentException(
                    axis + " rotation must be a multiple of "
                    + "90 degrees, got " + degrees + "; a partial turn would leave elements "
                    + "no longer axis-aligned");
        }
        return Math.floorMod(degrees / 90, 4);
    }

    private interface ElementTransform {
        BlockModel.Element apply(BlockModel.Element element);
    }

    private static List<BlockModel.Element> mapElements(
            List<BlockModel.Element> elements, ElementTransform transform) {
        List<BlockModel.Element> rotated = new ArrayList<>(elements.size());
        for (BlockModel.Element element : elements) {
            rotated.add(transform.apply(element));
        }
        return rotated;
    }

    // ===============================================================
    // Quarter turns
    // ===============================================================

    /** Centre of the block in model space, the point every rotation turns about. */
    private static float centre() {
        return BlockModel.MODEL_SPACE_UNITS / 2.0f;
    }

    /**
     * One quarter turn about the Y axis: north becomes east.
     */
    private static BlockModel.Element rotateElementY90(BlockModel.Element element) {
        float c = centre();
        Vector3f from = element.getFrom();
        Vector3f to = element.getTo();

        Vector3f a = new Vector3f(c - (from.z - c), from.y, c + (from.x - c));
        Vector3f b = new Vector3f(c - (to.z - c), to.y, c + (to.x - c));

        return new BlockModel.Element(min(a, b), max(a, b), remapFaces(element, Y_STEP));
    }

    /**
     * One quarter turn about the X axis: up becomes north.
     */
    private static BlockModel.Element rotateElementX90(BlockModel.Element element) {
        float c = centre();
        Vector3f from = element.getFrom();
        Vector3f to = element.getTo();

        Vector3f a = new Vector3f(from.x, c + (from.z - c), c - (from.y - c));
        Vector3f b = new Vector3f(to.x, c + (to.z - c), c - (to.y - c));

        return new BlockModel.Element(min(a, b), max(a, b), remapFaces(element, X_STEP));
    }

    /**
     * Where each face ends up after one quarter turn about Y.
     *
     * <p>Derived from the coordinate transform rather than chosen: a face normal
     * pointing north maps to one pointing east under the same arithmetic applied to
     * the corners, so geometry and face assignment cannot drift apart.
     */
    private static final Map<BlockModel.Face, BlockModel.Face> Y_STEP =
            new EnumMap<>(BlockModel.Face.class);

    /** Where each face ends up after one quarter turn about X. */
    private static final Map<BlockModel.Face, BlockModel.Face> X_STEP =
            new EnumMap<>(BlockModel.Face.class);

    static {
        Y_STEP.put(BlockModel.Face.NORTH, BlockModel.Face.EAST);
        Y_STEP.put(BlockModel.Face.EAST, BlockModel.Face.SOUTH);
        Y_STEP.put(BlockModel.Face.SOUTH, BlockModel.Face.WEST);
        Y_STEP.put(BlockModel.Face.WEST, BlockModel.Face.NORTH);
        Y_STEP.put(BlockModel.Face.UP, BlockModel.Face.UP);
        Y_STEP.put(BlockModel.Face.DOWN, BlockModel.Face.DOWN);

        X_STEP.put(BlockModel.Face.UP, BlockModel.Face.NORTH);
        X_STEP.put(BlockModel.Face.NORTH, BlockModel.Face.DOWN);
        X_STEP.put(BlockModel.Face.DOWN, BlockModel.Face.SOUTH);
        X_STEP.put(BlockModel.Face.SOUTH, BlockModel.Face.UP);
        X_STEP.put(BlockModel.Face.EAST, BlockModel.Face.EAST);
        X_STEP.put(BlockModel.Face.WEST, BlockModel.Face.WEST);
    }

    /**
     * Moves each face to its new direction, taking its cullface with it.
     *
     * <p>The cullface must rotate alongside the face it belongs to. Leaving it
     * behind would have a rotated stair culling against the wrong neighbour, which
     * shows up as holes appearing only at certain orientations.
     */
    private static Map<BlockModel.Face, BlockModel.FaceData> remapFaces(
            BlockModel.Element element, Map<BlockModel.Face, BlockModel.Face> step) {

        Map<BlockModel.Face, BlockModel.FaceData> rotated =
                new EnumMap<>(BlockModel.Face.class);

        for (Map.Entry<BlockModel.Face, BlockModel.FaceData> entry
                : element.getFaces().entrySet()) {
            BlockModel.Face destination = step.get(entry.getKey());
            BlockModel.FaceData data = entry.getValue();

            BlockModel.Face cullface = data.getCullface();
            BlockModel.Face rotatedCull = cullface == null ? null : step.get(cullface);

            rotated.put(destination, new BlockModel.FaceData(
                    data.getMaterialVariable(), data.getMaterial(),
                    rotatedCull, data.getRotation(), data.getUv()));
        }
        return rotated;
    }

    private static Vector3f min(Vector3f a, Vector3f b) {
        return new Vector3f(Math.min(a.x, b.x), Math.min(a.y, b.y), Math.min(a.z, b.z));
    }

    private static Vector3f max(Vector3f a, Vector3f b) {
        return new Vector3f(Math.max(a.x, b.x), Math.max(a.y, b.y), Math.max(a.z, b.z));
    }
}
