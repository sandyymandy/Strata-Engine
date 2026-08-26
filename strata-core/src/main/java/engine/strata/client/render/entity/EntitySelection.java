package engine.strata.client.render.entity;

import engine.strata.client.render.entity.model.EntityModel;
import engine.strata.common.util.Vec3f;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// EntitySelection
// ===============================================================

/**
 * Decides what the entity stage would draw, without drawing any of it.
 *
 * <p>Three questions, none of which is a GPU question: is this entity the local
 * player, and is the camera inside its own head; is it inside the view volume;
 * and where exactly does it go. Answering them here rather than inside
 * the submission loop is what lets a test assert what <em>would</em> be drawn
 * for a given world and camera mode with no window open &mdash; the same split
 * that made the layout engine and the tick monitor checkable.
 *
 * <p>Everything here is arithmetic on records. It allocates a result list per
 * call, which is deliberate at this stage: the batched path will want a reusable
 * buffer, and adding one before there is anything to measure would be a
 * complication bought on credit.
 */
public final class EntitySelection {

    private EntitySelection() {
    }

    /**
     * A test against the camera's view volume.
     *
     * <p>Narrow on purpose. {@code Camera::isAabbVisible} satisfies it exactly,
     * so the real renderer passes a method reference and a test passes a lambda
     * &mdash; and neither needs the other's setup. A whole camera would drag in a
     * render surface and the client singleton to answer one boolean.
     */
    @FunctionalInterface
    public interface ViewVolume {

        /**
         * @return {@code true} when any part of the box may be on screen.
         */
        boolean isVisible(float minX, float minY, float minZ,
                          float maxX, float maxY, float maxZ);
    }

    /**
     * Selects the entities to draw this frame.
     *
     * @param view         where entities and their interpolated positions come from.
     * @param volume       the camera's view volume.
     * @param thirdPerson  whether the camera is outside the local player's head.
     * @param partialTicks progress through the current tick, in {@code [0,1]}.
     * @return one request per entity that would be drawn, in view order.
     */
    public static List<EntityDrawRequest> select(EntityRenderView view, ViewVolume volume,
                                                 boolean thirdPerson, float partialTicks) {
        List<EntitySnapshot> entities = view.snapshot(partialTicks);
        List<EntityDrawRequest> requests = new ArrayList<>(entities.size());

        for (EntitySnapshot entity : entities) {
            /*
             * The local player in first person is drawn, but not whole: the camera is
             * inside its head, so the subtree it sits in comes off and the body it is
             * attached to stays. Not culled either — the box is measured about the
             * entity, so a camera inside it is trivially inside the volume, and asking
             * is a wasted test rather than a wrong answer.
             */
            boolean firstPerson = entity.localPlayer() && !thirdPerson;
            if (!firstPerson && !isVisible(entity, volume)) {
                continue;
            }
            requests.add(new EntityDrawRequest(
                    entity.entityId(), entity.asset(),
                    entity.x(), entity.y(), entity.z(),
                    entity.yaw(), entity.headYawLead(), entity.headPitch(),
                    entity.localPlayer(), firstPerson));
        }
        return requests;
    }

    /**
     * Tests an entity's world-space bounds against the view volume.
     *
     * <p>The model's bounds are measured at rest and in model space, so they are
     * offset by the entity's position to reach the world. Yaw is <em>not</em>
     * applied to the box; instead the horizontal extent is taken as a radius
     * about the entity, which is the same box at every facing.
     *
     * <p>That is deliberately conservative. Rotating the box would be tighter and
     * would also mean a model could be culled or not depending on which way it
     * happened to be looking, which is a class of flicker that is very hard to
     * reproduce on purpose. Over-drawing a few entities at the edge of the screen
     * costs a draw; culling one that should be visible is a missing character.
     */
    private static boolean isVisible(EntitySnapshot entity, ViewVolume volume) {
        EntityModel model = entity.asset().model();
        Vec3f min = model.boundsMin();
        Vec3f max = model.boundsMax();

        float radius = Math.max(
                Math.max(Math.abs(min.getX()), Math.abs(max.getX())),
                Math.max(Math.abs(min.getZ()), Math.abs(max.getZ())));

        float x = (float) entity.x();
        float y = (float) entity.y();
        float z = (float) entity.z();

        return volume.isVisible(
                x - radius, y + min.getY(), z - radius,
                x + radius, y + max.getY(), z + radius);
    }
}
