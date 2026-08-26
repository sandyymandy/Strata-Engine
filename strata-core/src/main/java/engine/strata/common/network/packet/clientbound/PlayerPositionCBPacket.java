package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;

// ===============================================================
// PlayerPositionCBPacket
// ===============================================================

/**
 * Where the server says the player is, and how it says the player is moving.
 *
 * <p>The authoritative answer to a run of {@link PlayerInputSBPacket}, naming the
 * last input it accounts for. A client that has predicted past that point knows
 * exactly which of its own inputs are still unconfirmed, which is the whole basis of
 * reconciliation &mdash; and is why the sequence number matters more than the
 * position does.
 *
 * <h2>Why the velocity is here</h2>
 *
 * <p>A position alone is not a state a client can rewind to. The solver's state
 * includes real momentum and ground contact, so a client that snapped position while
 * keeping the velocity it predicted would be corrected in position and wrong in its
 * derivative &mdash; a divergence that re-diverges on the very next tick instead of
 * converging, worst mid-fall, which is when corrections are likeliest.
 *
 * <p>This is the physics-owned momentum from the body, not the entity's wish velocity:
 * the wish is an input the client already has, and the momentum is the accumulated
 * answer it cannot reconstruct without replaying everything.
 *
 * <h2>Why it is still one packet</h2>
 *
 * <p>The tempting alternative is a separate player-state packet. Two halves of one
 * answer that can arrive apart will eventually arrive apart, and a reconciliation
 * reading a position from one tick against a velocity from another is a bug that only
 * shows up under load.
 *
 * @param x            authoritative world X.
 * @param y            authoritative world Y.
 * @param z            authoritative world Z.
 * @param yaw          authoritative yaw, in degrees.
 * @param pitch        authoritative pitch, in degrees.
 * @param velX         authoritative momentum X, in blocks/s.
 * @param velY         authoritative momentum Y, in blocks/s.
 * @param velZ         authoritative momentum Z, in blocks/s.
 * @param onGround     whether the server had the player resting on a surface.
 * @param lastSequence the last input sequence this position accounts for.
 * @param serverTick   the tick the server held when it sent this. Carried here rather
 *                     than in a packet of its own because this one already reaches
 *                     every player every tick and is already the authoritative-state
 *                     packet: a clock stamp costs a field, where a heartbeat would
 *                     cost a packet and could still arrive without one.
 */
public record PlayerPositionCBPacket(
        double x, double y, double z, float yaw, float pitch,
        double velX, double velY, double velZ, boolean onGround, int lastSequence,
        long serverTick)
        implements Packet<ClientContext> {

    /*
     * Additive within the frame: the container's keys are named, and this packet's id
     * is its declaration order in Packets, which did not move. Both ends still ship
     * together — there is no version negotiation yet — but nothing below this shifted.
     */
    public static final DataCodec<PlayerPositionCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putDouble("x", packet.x())
                    .putDouble("y", packet.y())
                    .putDouble("z", packet.z())
                    .putFloat("a", packet.yaw())
                    .putFloat("p", packet.pitch())
                    .putDouble("vx", packet.velX())
                    .putDouble("vy", packet.velY())
                    .putDouble("vz", packet.velZ())
                    .putBoolean("g", packet.onGround())
                    .putInt("n", packet.lastSequence())
                    .putLong("t", packet.serverTick()),
            source -> new PlayerPositionCBPacket(
                    source.getDouble("x"), source.getDouble("y"), source.getDouble("z"),
                    source.getFloat("a"), source.getFloat("p"),
                    source.getDouble("vx"), source.getDouble("vy"), source.getDouble("vz"),
                    source.getBoolean("g"), source.getInt("n"),
                    source.getLong("t")));

    public static final PacketSpec<PlayerPositionCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("player_position"), ConnectionState.PLAY, CODEC)
            .handler((packet, context) -> context.correctLocalPlayer(packet));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
