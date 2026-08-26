package engine.strata.common.world.block;

// ===============================================================
// BlockMaterial
// ===============================================================

/**
 * Maps each of a block's six faces to a {@link FaceMaterial}, allowing several
 * faces to share one material.
 *
 * <p>This is the "define a few materials, assign them to faces" model from the
 * original engine: a grass block defines three materials (top, side, bottom) and
 * points its four side faces at the same one. Because the mapping is explicit per
 * face, a directional block can reassign faces freely &mdash; e.g. a furnace
 * front on a chosen side &mdash; without duplicating the shared materials.
 *
 * <p>Face order matches the mesher's {@code Face} enum indices: 0 up, 1 down,
 * 2 north, 3 south, 4 west, 5 east.
 */
public final class BlockMaterial {

    /** Number of faces on a full cube. */
    public static final int FACE_COUNT = 6;

    public static final int FACE_UP = 0;
    public static final int FACE_DOWN = 1;
    public static final int FACE_NORTH = 2;
    public static final int FACE_SOUTH = 3;
    public static final int FACE_WEST = 4;
    public static final int FACE_EAST = 5;

    private final FaceMaterial[] faces;

    private BlockMaterial(FaceMaterial[] faces) {
        this.faces = faces;
    }

    // ===============================================================
    // Factories
    // ===============================================================

    /**
     * A block with the same material on every face.
     *
     * @param material the material for all six faces.
     * @return the block material.
     */
    public static BlockMaterial uniform(FaceMaterial material) {
        FaceMaterial[] faces = new FaceMaterial[FACE_COUNT];
        for (int i = 0; i < FACE_COUNT; i++) {
            faces[i] = material;
        }
        return new BlockMaterial(faces);
    }

    /**
     * A grass/log-style block: distinct top and bottom, one shared material on
     * all four sides.
     *
     * @param top    the up-face material.
     * @param side   the material shared by north/south/west/east.
     * @param bottom the down-face material.
     * @return the block material.
     */
    public static BlockMaterial topSideBottom(FaceMaterial top, FaceMaterial side, FaceMaterial bottom) {
        FaceMaterial[] faces = new FaceMaterial[FACE_COUNT];
        faces[FACE_UP] = top;
        faces[FACE_DOWN] = bottom;
        faces[FACE_NORTH] = side;
        faces[FACE_SOUTH] = side;
        faces[FACE_WEST] = side;
        faces[FACE_EAST] = side;
        return new BlockMaterial(faces);
    }

    /** @return a builder for full per-face control (directional blocks). */
    public static Builder builder(FaceMaterial defaultMaterial) {
        return new Builder(defaultMaterial);
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * @param faceIndex one of the {@code FACE_*} constants.
     * @return the material assigned to that face.
     */
    public FaceMaterial face(int faceIndex) {
        return faces[faceIndex];
    }

    // ===============================================================
    // Builder
    // ===============================================================

    /**
     * Assigns a material to each face individually, seeded from a default so only
     * the differing faces need to be set. Enables directional blocks.
     */
    public static final class Builder {

        private final FaceMaterial[] faces = new FaceMaterial[FACE_COUNT];

        private Builder(FaceMaterial defaultMaterial) {
            for (int i = 0; i < FACE_COUNT; i++) {
                faces[i] = defaultMaterial;
            }
        }

        public Builder face(int faceIndex, FaceMaterial material) {
            faces[faceIndex] = material;
            return this;
        }

        public BlockMaterial build() {
            return new BlockMaterial(faces.clone());
        }
    }
}
