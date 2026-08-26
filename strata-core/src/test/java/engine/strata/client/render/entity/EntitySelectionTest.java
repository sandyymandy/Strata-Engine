package engine.strata.client.render.entity;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.entity.format.RawModel;
import engine.strata.client.render.entity.format.RawModel.RawCuboid;
import engine.strata.client.render.entity.format.RawModel.RawCuboidFace;
import engine.strata.client.render.entity.format.RawModel.RawElement;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.RawModel.RawTexture;
import engine.strata.client.render.entity.model.EntityRig;
import engine.strata.client.render.entity.model.EntityAsset;
import engine.strata.client.render.entity.model.EntityModel;
import engine.strata.client.render.entity.model.ModelBaker;
import engine.strata.common.util.Vec3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// EntitySelectionTest
// ===============================================================

/**
 * What the entity stage would draw, asserted without opening a window.
 *
 * <p>Every render class in the tree before this one was untested, because a test
 * cannot open a Vulkan device. But which entities are drawn, at what position,
 * and whether the local player is among them are not GPU questions &mdash; they
 * are arithmetic over a list of positions and one boolean about the camera. This
 * is the split that made {@code TextEditor}, {@code Flow} and {@code TickMonitor}
 * checkable, applied to the renderer.
 *
 * <p>The view volume arrives as a lambda rather than a real {@code Camera},
 * which would drag in a render surface and the client singleton to answer one
 * boolean.
 */
final class EntitySelectionTest {

    private static final float TOLERANCE = 0.0001f;

    /** A volume that admits everything, for tests that are not about culling. */
    private static final EntitySelection.ViewVolume EVERYTHING =
            (minX, minY, minZ, maxX, maxY, maxZ) -> true;

    /** One block, in authored model units. */
    private static final float BLOCK = 32.0f;

    // ===============================================================
    // Interpolation
    // ===============================================================

    @Test
    void aRemotePlayerIsDrawnAtItsInterpolatedPositionNotItsAuthoritativeOne() {
        /*
         * The point of the whole interpolation path. The server said 10.0 and then
         * 11.0; half a tick in, the player belongs at 10.5. Drawing them at the last
         * authoritative position instead is what makes a remote player visibly step
         * rather than walk, and it is invisible in a screenshot.
         */
        EntityAsset model = box();
        RecordingView view = new RecordingView(partialTicks -> List.of(
                new EntitySnapshot(7, model,
                        lerp(10.0, 11.0, partialTicks), 64.0, 20.0,
                        0.0f, 0.0f, 0.0f, false)));

        List<EntityDrawRequest> drawn =
                EntitySelection.select(view, EVERYTHING, false, 0.5f);

        assertEquals(1, drawn.size());
        assertEquals(10.5, drawn.get(0).x(), TOLERANCE);
        assertEquals(0.5f, view.lastPartialTicks,
                "the view is asked for the same instant the camera was updated with");
    }

    @Test
    void thePartialTickFactorReachesTheView() {
        EntityAsset model = box();
        RecordingView view = new RecordingView(partialTicks -> List.of(
                new EntitySnapshot(1, model, 0, 0, 0, 0.0f, 0.0f, 0.0f, false)));

        EntitySelection.select(view, EVERYTHING, false, 0.25f);
        assertEquals(0.25f, view.lastPartialTicks);

        EntitySelection.select(view, EVERYTHING, false, 0.75f);
        assertEquals(0.75f, view.lastPartialTicks);
    }

    // ===============================================================
    // The local player
    // ===============================================================

    @Test
    void theLocalPlayerIsMarkedFirstPersonRatherThanDropped() {
        EntityAsset model = box();
        EntityRenderView view = partialTicks -> List.of(
                new EntitySnapshot(1, model, 0, 64, 0, 0.0f, 0.0f, 0.0f, true),
                new EntitySnapshot(2, model, 5, 64, 0, 0.0f, 0.0f, 0.0f, false));

        List<EntityDrawRequest> firstPerson =
                EntitySelection.select(view, EVERYTHING, false, 0.0f);
        assertEquals(2, firstPerson.size(), "the body draws; only the head comes off");
        assertTrue(request(firstPerson, 1).firstPerson(),
                "the local player is the one the camera is inside");
        assertFalse(request(firstPerson, 2).firstPerson(),
                "a remote player is drawn whole");

        List<EntityDrawRequest> thirdPerson =
                EntitySelection.select(view, EVERYTHING, true, 0.0f);
        assertEquals(2, thirdPerson.size());
        assertFalse(request(thirdPerson, 1).firstPerson(),
                "behind the player, nothing is hidden");
    }

    @Test
    void theLocalPlayerInFirstPersonIsNeverCulled() {
        /*
         * The camera is inside the model's own bounds, so a volume that rejects
         * everything must not be asked: culling the body the camera is attached to
         * would take it away exactly when it is closest.
         */
        EntityAsset model = box();
        EntityRenderView view = partialTicks -> List.of(
                new EntitySnapshot(1, model, 0, 64, 0, 0.0f, 0.0f, 0.0f, true),
                new EntitySnapshot(2, model, 5, 64, 0, 0.0f, 0.0f, 0.0f, false));

        List<EntityDrawRequest> drawn = EntitySelection.select(
                view, (minX, minY, minZ, maxX, maxY, maxZ) -> false, false, 0.0f);

        assertEquals(1, drawn.size());
        assertEquals(1, drawn.get(0).entityId());
    }

    private static EntityDrawRequest request(List<EntityDrawRequest> requests, int entityId) {
        return requests.stream()
                .filter(request -> request.entityId() == entityId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("entity " + entityId + " was not drawn"));
    }

    @Test
    void aRemotePlayerIsNeverExcludedByTheCameraMode() {
        EntityAsset model = box();
        EntityRenderView view = partialTicks -> List.of(
                new EntitySnapshot(2, model, 5, 64, 0, 0.0f, 0.0f, 0.0f, false));

        assertEquals(1, EntitySelection.select(view, EVERYTHING, false, 0.0f).size());
        assertEquals(1, EntitySelection.select(view, EVERYTHING, true, 0.0f).size());
    }

    // ===============================================================
    // Culling
    // ===============================================================

    @Test
    void anEntityOutsideTheViewVolumeIsNotSubmitted() {
        EntityAsset model = box();
        EntityRenderView view = partialTicks -> List.of(
                new EntitySnapshot(1, model, 0, 64, 0, 0.0f, 0.0f, 0.0f, false),
                new EntitySnapshot(2, model, 500, 64, 0, 0.0f, 0.0f, 0.0f, false));

        /* A volume holding only the region around the origin. */
        EntitySelection.ViewVolume nearOrigin =
                (minX, minY, minZ, maxX, maxY, maxZ) -> minX < 10.0f && maxX > -10.0f;

        List<EntityDrawRequest> drawn =
                EntitySelection.select(view, nearOrigin, false, 0.0f);

        assertEquals(1, drawn.size());
        assertEquals(1, drawn.get(0).entityId(), "the distant entity was culled");
    }

    @Test
    void cullingTestsTheModelsBoundsAtTheEntitysPosition() {
        EntityAsset model = box();
        List<float[]> tested = new ArrayList<>();
        EntitySelection.ViewVolume recording = (minX, minY, minZ, maxX, maxY, maxZ) -> {
            tested.add(new float[] {minX, minY, minZ, maxX, maxY, maxZ});
            return true;
        };

        EntityRenderView view = partialTicks -> List.of(
                new EntitySnapshot(1, model, 100.0, 64.0, -50.0, 0.0f, 0.0f, 0.0f, false));
        EntitySelection.select(view, recording, false, 0.0f);

        assertEquals(1, tested.size());
        float[] box = tested.get(0);

        /* The model spans one block; its bounds are offset by where the entity stands. */
        assertEquals(64.0f, box[1], TOLERANCE, "the model's own origin is the entity's feet");
        assertEquals(65.0f, box[4], TOLERANCE, "and it is one block tall");
        assertTrue(box[0] < 100.0f && box[3] > 100.0f, "the box straddles the entity in x");
        assertTrue(box[2] < -50.0f && box[5] > -50.0f, "and in z");
    }

    @Test
    void theCullingBoxIsTheSameWhicheverWayTheEntityFaces() {
        /*
         * A box rotated with the entity would be tighter, and would also mean an
         * entity could be culled or not depending on which way it happened to be
         * looking — a flicker that is very hard to reproduce deliberately. A radius
         * about the entity is the same box at every facing.
         */
        EntityAsset model = box();
        List<float[]> tested = new ArrayList<>();
        EntitySelection.ViewVolume recording = (minX, minY, minZ, maxX, maxY, maxZ) -> {
            tested.add(new float[] {minX, minY, minZ, maxX, maxY, maxZ});
            return true;
        };

        for (float yaw : new float[] {0.0f, 45.0f, 90.0f, 180.0f, -137.0f}) {
            EntityRenderView view = partialTicks -> List.of(
                    new EntitySnapshot(1, model, 0, 0, 0, yaw, 0.0f, 0.0f, false));
            EntitySelection.select(view, recording, false, 0.0f);
        }

        for (int i = 1; i < tested.size(); i++) {
            for (int c = 0; c < 6; c++) {
                assertEquals(tested.get(0)[c], tested.get(i)[c], TOLERANCE,
                        "component " + c + " changed with yaw");
            }
        }
    }

    @Test
    void anEmptyWorldSubmitsNothing() {
        assertEquals(0, EntitySelection.select(
                partialTicks -> List.of(), EVERYTHING, false, 0.0f).size());
    }

    // ===============================================================
    // The transform
    // ===============================================================

    @Test
    void theTransformPutsTheModelOriginAtTheEntity() {
        EntityDrawRequest request =
                new EntityDrawRequest(1, box(), 12.0, 64.0, -3.0, 0.0f, 0.0f, 0.0f, false, false);

        Vector3f origin = request.transform(new Matrix4f())
                .transformPosition(new Vector3f(0, 0, 0));

        assertEquals(12.0f, origin.x, TOLERANCE);
        assertEquals(64.0f, origin.y, TOLERANCE);
        assertEquals(-3.0f, origin.z, TOLERANCE);
    }

    @Test
    void yawTurnsTheModelTheWayTheEntityIsFacing() {
        /*
         * Yaw is measured clockwise from north like a compass, and a rotation about +Y
         * turns the other way. A model that faces exactly backwards whenever it is not
         * looking straight ahead is easy to miss on something symmetrical.
         */
        EntityDrawRequest request =
                new EntityDrawRequest(1, box(), 0.0, 0.0, 0.0, 90.0f, 0.0f, 0.0f, false, false);

        Vector3f forward = request.transform(new Matrix4f())
                .transformPosition(new Vector3f(0, 0, 1));

        assertEquals(-1.0f, forward.x, TOLERANCE,
                "a quarter turn clockwise from +Z points at -X");
        assertEquals(0.0f, forward.z, TOLERANCE);
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** A view that remembers what it was asked, so the factor can be asserted. */
    private static final class RecordingView implements EntityRenderView {

        private final EntityRenderView delegate;
        private float lastPartialTicks = Float.NaN;

        RecordingView(EntityRenderView delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<EntitySnapshot> snapshot(float partialTicks) {
            this.lastPartialTicks = partialTicks;
            return delegate.snapshot(partialTicks);
        }
    }

    private static double lerp(double from, double to, float factor) {
        return from + (to - from) * factor;
    }

    /**
     * A one-block cube on one bone, baked the way a real model is, wrapped in the
     * asset the renderer would carry it in. The skin is absent because selection
     * never asks about textures.
     */
    private static EntityAsset box() {
        EntityModel model = ModelBaker.bake(new RawModel(400, "strata:box", null,
                new Vec3f(0, 0, 0), new Vec3f(BLOCK, BLOCK, BLOCK),
                List.of(),
                List.of(new RawTexture("skin", 16, 16)),
                List.of(new RawGroupBone("root", -1,
                        new Vec3f(0, 0, 0), new Vec3f(0, 0, 0), false,
                        List.of(new RawElement(RawModel.ELEMENT_CUBOID, 0)))),
                List.of(),
                List.of(new RawCuboid("body", 0,
                        new Vec3f(0, 0, 0), new Vec3f(0, 0, 0),
                        new Vec3f(-BLOCK / 2, 0, -BLOCK / 2),
                        new Vec3f(BLOCK / 2, BLOCK, BLOCK / 2),
                        0.0f, false,
                        List.of(
                                new RawCuboidFace(0, 0, 0, 16, 16, 0),
                                new RawCuboidFace(1, 0, 0, 16, 16, 0),
                                new RawCuboidFace(2, 0, 0, 16, 16, 0),
                                new RawCuboidFace(3, 0, 0, 16, 16, 0),
                                new RawCuboidFace(4, 0, 0, 16, 16, 0),
                                new RawCuboidFace(5, 0, 0, 16, 16, 0)))),
                List.of()),
                "box.strentity");
        return new EntityAsset(
                Identifier.of("strata", "models/entities/test"), model, null, new int[] {0},
                -1, -1, -1, EntityRig.DEFAULT);
    }
}
