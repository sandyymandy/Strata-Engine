package engine.strata.client.network;

import engine.strata.client.render.lod.LodManager;
import engine.strata.client.ui.hud.ChatHud;
import engine.strata.common.network.context.ChatSink;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.context.LodSink;
import engine.strata.common.network.context.RemotePlayers;
import engine.strata.common.network.context.WorldSink;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.util.ServerTick;
import engine.strata.common.registries.EntityRegistry;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.ClientWorld;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.Map;

// ===============================================================
// ClientPacketHandler
// ===============================================================

/**
 * What a client can do with what the server sends it, once it is in a world.
 *
 * <p>The packets decide what to call; this decides what those calls mean here. There is
 * deliberately no judgement in either half &mdash; each arrival has already been settled
 * by the only side entitled to settle it, and a client that second-guessed one would only
 * be arranging to disagree.
 *
 * <p>Runs on the client's tick, from {@code Connection.tick}.
 */
public final class ClientPacketHandler implements ClientContext, RemotePlayers {

    private static final Logger LOG = CoreLogger.get(ClientPacketHandler.class);

    private final ClientWorld world;
    private final LodManager lodManager;
    private final ClientPrediction prediction;
    private final ChatHud chat;

    /** This client's estimate of the server's clock, corrected by every position. */
    private final ServerTick serverTick;

    /**
     * The other people in this world, by the id the server named them with. Owned here
     * because this is what hears both the spawn and the removal.
     */
    private final Map<Integer, OtherClientPlayerEntity> otherPlayers = new HashMap<>();

    public ClientPacketHandler(ClientWorld world, LodManager lodManager,
                               ClientPrediction prediction, ChatHud chat,
                               ServerTick serverTick) {
        this.world = world;
        this.lodManager = lodManager;
        this.prediction = prediction;
        this.chat = chat;
        this.serverTick = serverTick;
    }

    // ===============================================================
    // What a packet may do here
    // ===============================================================

    @Override
    public WorldSink world() {
        return world;
    }

    @Override
    public LodSink lod() {
        return lodManager;
    }

    @Override
    public RemotePlayers players() {
        return this;
    }

    @Override
    public ChatSink chat() {
        return chat;
    }

    @Override
    public void correctLocalPlayer(PlayerPositionCBPacket packet) {
        prediction.onServerPosition(packet);
        /*
         * Uncompensated, and the name says so: this stamp is the tick the server held
         * when it sent the packet, so acting on it directly leaves the estimate one-way
         * latency behind. Closing that needs a measured round trip, which section 9
         * needs anyway - and two ways of measuring the same thing would be two things
         * to disagree.
         */
        serverTick.observeUncompensated(packet.serverTick());
    }

    /**
     * Never reached in practice: login is settled before this context exists, and a
     * login-state packet arriving in {@code PLAY} is refused on state before it gets
     * here. Implemented rather than left to throw because a server that wants to say why
     * it is closing should not be punished for saying it late.
     */
    @Override
    public void joined(LoginSuccessCBPacket packet) {
        LOG.warn("A second login for '{}'; ignored", packet.worldName());
    }

    @Override
    public void refused(String reason) {
        LOG.info("The server closed the link: {}", reason);
    }

    // ===============================================================
    // Other players
    // ===============================================================

    /**
     * Placed where the server said before it enters the world, so it never exists at the
     * origin for a tick. Adding it registers a physics body, which is where its collision
     * box comes from; the solver will not step it, because a player is self-stepped and
     * nothing on this side owns its input.
     */
    @Override
    public void spawn(int entityId, double x, double y, double z, float yaw, float pitch) {
        if (otherPlayers.containsKey(entityId)) {
            LOG.warn("A second spawn for player {}; ignored", entityId);
            return;
        }
        OtherClientPlayerEntity other =
                new OtherClientPlayerEntity(EntityRegistry.PLAYER, world);
        other.setPosition(x, y, z);
        world.addEntity(other);
        other.applyServerUpdate(x, y, z, yaw, pitch, false);
        otherPlayers.put(entityId, other);
        LOG.info("Player {} came into view ({} in sight)", entityId, otherPlayers.size());
    }

    /**
     * A position for a player that was never spawned is dropped rather than inventing
     * one. Movement says where somebody is, not that they exist, and a mirror that
     * spawned entities from it would hold things the authority never mentioned.
     */
    @Override
    public void move(int entityId, double x, double y, double z, float yaw, float pitch,
                     boolean onGround) {
        OtherClientPlayerEntity other = otherPlayers.get(entityId);
        if (other != null) {
            other.applyServerUpdate(x, y, z, yaw, pitch, onGround);
        }
    }

    /**
     * An id this client does not hold is not an error: a removal can outlive a spawn that
     * never arrived, and dropping it quietly is what leaves the two sides agreeing.
     */
    @Override
    public void remove(int entityId) {
        OtherClientPlayerEntity other = otherPlayers.remove(entityId);
        if (other == null) {
            return;
        }
        world.removeEntity(other);
        LOG.info("Player {} left view ({} in sight)", entityId, otherPlayers.size());
    }

    /** @return the other players this client is holding, by the server's id for them. */
    public Map<Integer, OtherClientPlayerEntity> otherPlayers() {
        return otherPlayers;
    }
}
