package engine.strata.common.world.block.model;

import engine.strata.api.registry.Identifier;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// BlockModelRotationTest
// ===============================================================

/**
 * Covers the quarter-turn model rotation that lets one authored model serve every
 * orientation of a block.
 *
 * <p>Rotation has two halves that must agree: the corner arithmetic and the face
 * remap. If they drift, a stair renders with its texture on the wrong side or culls
 * against the wrong neighbour — wrong only at certain facings, which is exactly the
 * kind of bug that survives casual testing. These tests pin both halves together.
 */
final class BlockModelRotationTest {

    private static final float UNITS = BlockModel.MODEL_SPACE_UNITS;

    /** A slab occupying the lower half and the northern third — asymmetric on every axis. */
    private static BlockModel asymmetricModel() {
        Map<BlockModel.Face, BlockModel.FaceData> faces =
                new EnumMap<>(BlockModel.Face.class);
        for (BlockModel.Face face : BlockModel.Face.values()) {
            faces.put(face, new BlockModel.FaceData("#all", null, face, 0, null));
        }
        BlockModel.Element element = new BlockModel.Element(
                new Vector3f(0, 0, 0), new Vector3f(UNITS, UNITS / 2, UNITS / 4), faces);

        return new BlockModel(Identifier.of("strata:test"), null, List.of(element),
                Map.of(), Map.of(), null, true);
    }

    private static BlockModel.Element onlyElement(BlockModel model) {
        return model.getElements().get(0);
    }

    // ===============================================================
    // Angle validation
    // ===============================================================

    @Test
    void zeroRotationReturnsTheSameInstance() {
        BlockModel model = asymmetricModel();
        assertSame(model, BlockModelRotation.rotate(model, 0, 0),
                "an unrotated variant must not pay for a copy");
    }

    @Test
    void nonQuarterTurnsAreRejected() {
        BlockModel model = asymmetricModel();
        assertThrows(IllegalArgumentException.class, () -> BlockModelRotation.rotate(model, 0, 45));
        assertThrows(IllegalArgumentException.class, () -> BlockModelRotation.rotate(model, 30, 0));
    }

    @Test
    void negativeAndOverfullAnglesNormalise() {
        BlockModel model = asymmetricModel();

        BlockModel minus90 = BlockModelRotation.rotate(model, 0, -90);
        BlockModel plus270 = BlockModelRotation.rotate(model, 0, 270);
        assertEquals(onlyElement(plus270).getFrom(), onlyElement(minus90).getFrom(),
                "-90 and 270 describe the same turn");

        BlockModel full = BlockModelRotation.rotate(model, 0, 360);
        assertEquals(onlyElement(model).getFrom(), onlyElement(full).getFrom(),
                "a full turn must land back where it started");
    }

    // ===============================================================
    // Geometry
    // ===============================================================

    @Test
    void quarterTurnKeepsElementsAxisAlignedAndInsideTheBlock() {
        BlockModel model = asymmetricModel();

        for (int y = 0; y < 360; y += 90) {
            for (int x = 0; x < 360; x += 90) {
                BlockModel.Element element = onlyElement(BlockModelRotation.rotate(model, x, y));
                Vector3f from = element.getFrom();
                Vector3f to = element.getTo();

                assertTrue(from.x <= to.x && from.y <= to.y && from.z <= to.z,
                        "from must stay the minimum corner at x=" + x + " y=" + y);
                for (float v : new float[]{from.x, from.y, from.z, to.x, to.y, to.z}) {
                    assertTrue(v >= 0 && v <= UNITS,
                            "rotation must keep geometry inside the block, got " + v);
                }
            }
        }
    }

    @Test
    void quarterTurnPreservesVolume() {
        BlockModel model = asymmetricModel();
        Vector3f from = onlyElement(model).getFrom();
        Vector3f to = onlyElement(model).getTo();
        float volume = (to.x - from.x) * (to.y - from.y) * (to.z - from.z);

        for (int y = 0; y < 360; y += 90) {
            BlockModel.Element rotated = onlyElement(BlockModelRotation.rotate(model, 0, y));
            Vector3f rf = rotated.getFrom();
            Vector3f rt = rotated.getTo();
            float rotatedVolume = (rt.x - rf.x) * (rt.y - rf.y) * (rt.z - rf.z);
            assertEquals(volume, rotatedVolume, 1e-3, "volume changed at y=" + y);
        }
    }

    @Test
    void yRotationLeavesHeightUntouched() {
        BlockModel model = asymmetricModel();
        BlockModel.Element rotated = onlyElement(BlockModelRotation.rotate(model, 0, 90));

        assertEquals(0, rotated.getFrom().y, 1e-4);
        assertEquals(UNITS / 2, rotated.getTo().y, 1e-4,
                "turning about the vertical axis must not change how tall a slab is");
    }

    @Test
    void yRotationMovesTheNorthEdgeToTheEast() {
        BlockModel model = asymmetricModel();
        /* The source spans z in [0, UNITS/4] — the northern quarter. */
        BlockModel.Element rotated = onlyElement(BlockModelRotation.rotate(model, 0, 90));

        assertEquals(UNITS * 3 / 4, rotated.getFrom().x, 1e-4);
        assertEquals(UNITS, rotated.getTo().x, 1e-4,
                "the northern quarter must become the eastern quarter");
        assertEquals(0, rotated.getFrom().z, 1e-4);
        assertEquals(UNITS, rotated.getTo().z, 1e-4);
    }

    @Test
    void fourQuarterTurnsReturnToTheOriginalGeometry() {
        BlockModel model = asymmetricModel();
        BlockModel.Element original = onlyElement(model);

        BlockModel turned = model;
        for (int i = 0; i < 4; i++) {
            turned = BlockModelRotation.rotate(turned, 0, 90);
        }

        assertEquals(original.getFrom(), onlyElement(turned).getFrom());
        assertEquals(original.getTo(), onlyElement(turned).getTo());
    }

    // ===============================================================
    // Faces
    // ===============================================================

    @Test
    void yRotationCyclesTheHorizontalFaces() {
        BlockModel rotated = BlockModelRotation.rotate(asymmetricModel(), 0, 90);
        Map<BlockModel.Face, BlockModel.FaceData> faces = onlyElement(rotated).getFaces();

        assertEquals(6, faces.size(), "no face may be lost or merged by a rotation");
        for (BlockModel.Face face : BlockModel.Face.values()) {
            assertNotNull(faces.get(face), face + " is missing after rotation");
        }
    }

    @Test
    void cullfaceRotatesWithItsFace() {
        /*
         * The source marks every face's cullface as its own direction. After a
         * quarter turn each face must sit on its new direction AND cull against that
         * same new direction — if the cullface were left behind, a rotated stair
         * would cull against the wrong neighbour and show holes.
         */
        BlockModel rotated = BlockModelRotation.rotate(asymmetricModel(), 0, 90);

        for (Map.Entry<BlockModel.Face, BlockModel.FaceData> entry
                : onlyElement(rotated).getFaces().entrySet()) {
            assertEquals(entry.getKey(), entry.getValue().getCullface(),
                    "cullface must travel with its face; " + entry.getKey() + " did not");
        }
    }

    @Test
    void yRotationLeavesVerticalFacesInPlace() {
        BlockModel source = asymmetricModel();
        BlockModel rotated = BlockModelRotation.rotate(source, 0, 90);

        assertNotNull(onlyElement(rotated).getFaces().get(BlockModel.Face.UP));
        assertNotNull(onlyElement(rotated).getFaces().get(BlockModel.Face.DOWN));
    }

    @Test
    void xRotationByOneEightyFlipsTopAndBottom() {
        BlockModel model = asymmetricModel();
        BlockModel flipped = BlockModelRotation.rotate(model, 180, 0);
        BlockModel.Element element = onlyElement(flipped);

        /* The lower half becomes the upper half. */
        assertEquals(UNITS / 2, element.getFrom().y, 1e-4);
        assertEquals(UNITS, element.getTo().y, 1e-4);
        assertEquals(6, element.getFaces().size());
    }

    @Test
    void faceMaterialsAndUvsSurviveRotation() {
        BlockModel rotated = BlockModelRotation.rotate(asymmetricModel(), 0, 180);

        for (BlockModel.FaceData data : onlyElement(rotated).getFaces().values()) {
            assertEquals("#all", data.getMaterialVariable(),
                    "the material binding must follow its face through a rotation");
            assertNull(data.getUv(), "an unset UV must stay unset rather than be invented");
        }
    }

    @Test
    void rotationDoesNotMutateTheSourceModel() {
        BlockModel model = asymmetricModel();
        Vector3f before = new Vector3f(onlyElement(model).getFrom());

        BlockModelRotation.rotate(model, 90, 90);

        assertEquals(before, onlyElement(model).getFrom(),
                "models are shared between states; rotating one must not disturb the source");
    }
}
