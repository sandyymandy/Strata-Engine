package engine.strata.common.network.packet.clientbound;

import engine.strata.api.data.DataCodec;
import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketSpec;

// ===============================================================
// LoginSuccessCBPacket
// ===============================================================

/**
 * The server's answer to a hello it accepted: which world the client has joined, and
 * where in it the player starts.
 *
 * <p>This is what a client cannot begin without. Before it, a client has a connection
 * and nothing else &mdash; no world, no player, nothing to draw. The mirror is built
 * from what arrives here, which is the point: a client does not have a world until the
 * server says which one, and the code that pretended otherwise was reading the seed out
 * of a server object it happened to share a process with.
 *
 * <p>The seed is carried because client-side effects may key off it, never to generate
 * with. A mirror that generated terrain would be deciding what the world contains.
 *
 * @param worldName the name of the world joined.
 * @param seed      that world's seed.
 * @param spawnX    where this player starts.
 * @param spawnY    where this player starts.
 * @param spawnZ    where this player starts.
 * @param serverTick the tick the server is on. A joining client starts its estimate
 *                  from a value rather than from zero, so nothing timed is wrong for
 *                  the first second of a session while the clock finds its feet.
 */
public record LoginSuccessCBPacket(
        String worldName, long seed, double spawnX, double spawnY, double spawnZ,
        long serverTick)
        implements Packet<ClientContext> {

    public static final DataCodec<LoginSuccessCBPacket> CODEC = DataCodec.of(
            (packet, target) -> target
                    .putString("n", packet.worldName())
                    .putLong("s", packet.seed())
                    .putDouble("x", packet.spawnX())
                    .putDouble("y", packet.spawnY())
                    .putDouble("z", packet.spawnZ())
                    .putLong("t", packet.serverTick()),
            source -> new LoginSuccessCBPacket(
                    source.getString("n"),
                    source.getLong("s"),
                    source.getDouble("x"),
                    source.getDouble("y"),
                    source.getDouble("z"),
                    source.getLong("t")
            )
    );

    public static final PacketSpec<LoginSuccessCBPacket, ClientContext> SPEC = PacketSpec
            .clientbound(Identifier.ofEngine("login_success"), ConnectionState.LOGIN, CODEC)
            .handler((packet, context) -> context.joined(packet));

    @Override
    public PacketSpec<?, ?> spec() {
        return SPEC;
    }
}
