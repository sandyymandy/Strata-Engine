package engine.strata.client.render.entity;

import engine.strata.api.registry.Identifier;
import engine.strata.client.network.OtherClientPlayerEntity;
import engine.strata.client.render.entity.model.EntityAsset;
import engine.strata.client.render.entity.model.EntityModelLoader;
import engine.strata.common.entity.Entity;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.World;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// ClientEntityView
// ===============================================================

/**
 * The client's answer to {@link EntityRenderView}: what the mirror world holds,
 * turned into positions to draw at.
 *
 * <p>This is the only class that knows both an entity and a renderer, and it
 * points one way. The simulation packages may not name anything under
 * {@code engine.strata.client} at all, so the renderer reaches for the world
 * rather than the world announcing itself &mdash; and the stage on the far side
 * of this interface never learns that a {@code World} exists.
 *
 * <h2>Two kinds of interpolation, resolved here</h2>
 *
 * <p>A remote player's position arrives at the server's tick rate and is
 * interpolated between the last two <em>authoritative</em> updates, because its
 * tick-captured previous position is not when it actually moved. The local
 * player is stepped by this client and is interpolated between the last two
 * ticks, exactly as the camera does it. Both leave here as plain numbers, so
 * nothing downstream has to know which kind of entity it is looking at.
 */
public final class ClientEntityView implements EntityRenderView {

    private final World world;
    private final Entity localPlayer;
    private final EntityModelLoader loader;
    private final Identifier playerModel;

    /**
     * @param world       the mirror world holding the entities.
     * @param localPlayer the player this client is rendering from.
     * @param loader      where models come from.
     * @param playerModel which model a player wears, from the client config.
     */
    public ClientEntityView(World world, Entity localPlayer,
                            EntityModelLoader loader, Identifier playerModel) {
        this.world = world;
        this.localPlayer = localPlayer;
        this.loader = loader;
        this.playerModel = playerModel;
    }

    @Override
    public List<EntitySnapshot> snapshot(float partialTicks) {
        List<Entity> entities = world.getEntities();
        List<EntitySnapshot> snapshots = new ArrayList<>(entities.size());

        for (Entity entity : entities) {
            EntityAsset asset = loader.load(modelOf(entity));
            if (asset == null) {
                /* Reported once by the loader; drawing nothing beats drawing a guess. */
                continue;
            }
            snapshots.add(entity instanceof OtherClientPlayerEntity remote
                    ? remoteSnapshot(remote, asset, partialTicks)
                    : localSnapshot(entity, asset, partialTicks));
        }
        return snapshots;
    }

    /**
     * A player driven from elsewhere, drawn between the two most recent
     * authoritative updates.
     */
    private EntitySnapshot remoteSnapshot(
            OtherClientPlayerEntity remote, EntityAsset asset, float partialTicks) {
        /*
         * The interpolated angle is the head's — that is what the server replicates and
         * what the camera of the player it belongs to was pointing. Which way the body
         * faces is worked out on this side by the entity's own tick, from that same head
         * yaw, so it needs no packet of its own.
         */
        float headYaw = remote.renderYaw(partialTicks);
        return new EntitySnapshot(
                remote.getId(), asset,
                remote.renderX(partialTicks),
                remote.renderY(partialTicks),
                remote.renderZ(partialTicks),
                remote.getBodyYaw(),
                shorterWayRound(headYaw - remote.getBodyYaw()),
                remote.renderPitch(partialTicks),
                remote == localPlayer);
    }

    /**
     * Anything this client steps itself, drawn between the last two ticks.
     *
     * <p>The same arithmetic the camera runs, deliberately: an entity and the
     * camera watching it interpolated by different amounts is a model that
     * appears to slide relative to the world.
     */
    private EntitySnapshot localSnapshot(
            Entity entity, EntityAsset asset, float partialTicks) {
        Vec3d position = entity.getPosition();
        return new EntitySnapshot(
                entity.getId(), asset,
                lerp(entity.prevX, position.getX(), partialTicks),
                lerp(entity.prevY, position.getY(), partialTicks),
                lerp(entity.prevZ, position.getZ(), partialTicks),
                entity.getBodyYaw(),
                shorterWayRound(entity.getHeadYaw() - entity.getBodyYaw()),
                entity.getHeadPitch(),
                entity == localPlayer);
    }

    /**
     * The head's lead over the body, taking the short way round.
     *
     * <p>A player looking just past due south has a head at 179 and a body at
     * -179, which is two degrees of lead and 358 of arithmetic. Without this the
     * head would whip most of a full circle every time somebody looked behind
     * them.
     */
    private static float shorterWayRound(float degrees) {
        float delta = degrees % 360.0f;
        if (delta > 180.0f) {
            delta -= 360.0f;
        } else if (delta < -180.0f) {
            delta += 360.0f;
        }
        return delta;
    }

    /**
     * Which model an entity wears.
     *
     * <p>Every entity is a player at present, so every entity gets the configured
     * player model. A real mapping belongs with the entity type rather than here,
     * and arrives when there is a second kind of entity to distinguish.
     */
    private Identifier modelOf(Entity entity) {
        return playerModel;
    }

    private static double lerp(double from, double to, float partialTicks) {
        return from + (to - from) * partialTicks;
    }
}
