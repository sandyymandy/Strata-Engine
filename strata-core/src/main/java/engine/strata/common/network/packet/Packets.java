package engine.strata.common.network.packet;

import engine.strata.common.network.Chat;
import engine.strata.common.network.packet.clientbound.AddPlayerCBPacket;
import engine.strata.common.network.packet.clientbound.BlockUpdateCBPacket;
import engine.strata.common.network.packet.clientbound.ChatMessageCBPacket;
import engine.strata.common.network.packet.clientbound.ChunkDataCBPacket;
import engine.strata.common.network.packet.clientbound.DisconnectCBPacket;
import engine.strata.common.network.packet.clientbound.EmptyChunksCBPacket;
import engine.strata.common.network.packet.clientbound.EmptyLodSectionCBPacket;
import engine.strata.common.network.packet.clientbound.LodSectionCBPacket;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerMovedCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.clientbound.RemovePlayerCBPacket;
import engine.strata.common.network.packet.clientbound.SystemMessageCBPacket;
import engine.strata.common.network.packet.serverbound.BlockActionSBPacket;
import engine.strata.common.network.packet.serverbound.ChatSBPacket;
import engine.strata.common.network.packet.serverbound.HelloSBPacket;
import engine.strata.common.network.packet.serverbound.LodRequestSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// Packets
// ===============================================================

/**
 * The packet table.
 *
 *
 * <p>This is a deliberately short list: what it takes for a client to play without
 * touching the world directly. Movement as an intent, a block edit as an attempt, the
 * two answers to those, chunks to have something to play in, and coarse sections for
 * the distance those chunks cannot reach. Everything else waits until something needs
 * it.
 *
 * <p>Two of them carry a position and nothing else, which is not an oversight:
 * "there is nothing here" is a result the client cannot work out for itself, and one
 * it cannot draw correctly without.
 */
public final class Packets {

    private static final Logger LOG = CoreLogger.get(Packets.class);

    /**
     * What this build speaks, checked before anything else is believed.
     *
     * <p>Separate from the engine's version and from the save format's: those change
     * when features or files change, and this changes only when the shape of what
     * crosses a connection does. It answers whether two builds agree about a packet's
     * fields; {@link PacketRegistry#fingerprint()} answers whether they hold the same
     * packets at all, which version cannot see and sorted ids make worth asking.
     */
    public static final int PROTOCOL_VERSION = 6;

    /**
     * Loads every packet, which is what registers it.
     *
     * <p>Order here is for reading only. Wire ids are handed out in sorted identifier
     * order when the table freezes, so a packet may be listed wherever it belongs.
     */
    private static void registerAll() {
        // Play
        PacketRegistry.register(PlayerInputSBPacket.SPEC);
        PacketRegistry.register(BlockActionSBPacket.SPEC);
        PacketRegistry.register(PlayerPositionCBPacket.SPEC);
        PacketRegistry.register(BlockUpdateCBPacket.SPEC);
        PacketRegistry.register(ChunkDataCBPacket.SPEC);
        PacketRegistry.register(EmptyChunksCBPacket.SPEC);
        PacketRegistry.register(LodRequestSBPacket.SPEC);
        PacketRegistry.register(LodSectionCBPacket.SPEC);
        PacketRegistry.register(EmptyLodSectionCBPacket.SPEC);

        // Chat
        PacketRegistry.register(ChatSBPacket.SPEC);
        PacketRegistry.register(ChatMessageCBPacket.SPEC);
        PacketRegistry.register(SystemMessageCBPacket.SPEC);

        // Login
        PacketRegistry.register(HelloSBPacket.SPEC);
        PacketRegistry.register(LoginSuccessCBPacket.SPEC);
        PacketRegistry.register(DisconnectCBPacket.SPEC);

        // Other players
        PacketRegistry.register(AddPlayerCBPacket.SPEC);
        PacketRegistry.register(PlayerMovedCBPacket.SPEC);
        PacketRegistry.register(RemovePlayerCBPacket.SPEC);
    }

    private Packets() {
    }

    /**
     * Forces this class to load, and with it every registration above.
     *
     * <p>A decoder reaching an empty registry would reject every id as unknown, which
     * reads as a protocol mismatch rather than as the class-loading order it is.
     */
    static void touch() {
        if (PacketRegistry.registeredCount() == 0) {
            throw new IllegalStateException(
                    "Packet table is empty after loading");
        }
    }

    static {
        registerAll();
        LOG.debug("{} packets registered", PacketRegistry.registeredCount());
    }
}
