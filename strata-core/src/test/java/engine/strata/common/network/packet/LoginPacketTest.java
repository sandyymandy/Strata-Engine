package engine.strata.common.network.packet;

import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketCodec;
import engine.strata.common.network.packet.PacketFormatException;
import engine.strata.common.network.packet.PacketRegistry;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.clientbound.DisconnectCBPacket;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.serverbound.HelloSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.testsupport.TestRegistries;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// LoginPacketTest
// ===============================================================

/**
 * Covers the login exchange: that it round-trips, and that the states keep each half of
 * the conversation out of the other.
 */
final class LoginPacketTest {

    /** Packets are registry content, so the backing store has to exist first. */
    @BeforeAll
    static void installRegistries() {
        TestRegistries.install();
    }


    // ===============================================================
    // Round trips
    // ===============================================================

    @Test
    void aHelloSurvivesTheRoundTrip() {
        HelloSBPacket sent = HelloSBPacket.of(12, true);

        assertEquals(sent, roundTrip(sent, ConnectionState.LOGIN, PacketFlow.SERVER_BOUND));
    }

    @Test
    void aLoginSuccessCarriesTheWorldAClientCannotStartWithout() {
        LoginSuccessCBPacket sent =
                new LoginSuccessCBPacket("World", -8_123_456_789L, 1.5, 91.25, -3.75, 4_096L);

        LoginSuccessCBPacket received = (LoginSuccessCBPacket) roundTrip(
                sent, ConnectionState.LOGIN, PacketFlow.CLIENT_BOUND);

        assertEquals("World", received.worldName());
        assertEquals(-8_123_456_789L, received.seed(),
                "a seed is a long and a negative one is ordinary; truncating it would "
                        + "give the client a different world's number");
        assertEquals(1.5, received.spawnX());
        assertEquals(91.25, received.spawnY());
        assertEquals(-3.75, received.spawnZ());
    }

    @Test
    void aDisconnectCarriesSomethingAPersonCanRead() {
        DisconnectCBPacket sent = new DisconnectCBPacket("Your client is out of date.");

        assertEquals(sent, roundTrip(sent, ConnectionState.LOGIN, PacketFlow.CLIENT_BOUND));
    }

    // ===============================================================
    // The states are the point
    // ===============================================================

    @Test
    void aLoginPacketIsNotAcceptedInPlay() {
        byte[] frame = PacketCodec.encode(HelloSBPacket.of(8, false));

        PacketFormatException refused = assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.PLAY, PacketFlow.SERVER_BOUND));

        assertTrue(refused.getMessage().contains("belongs to state LOGIN"),
                "a hello after login is a client repeating itself or a peer confused "
                        + "about where it is; either way it is refused on state: "
                        + refused.getMessage());
    }

    @Test
    void aPlayPacketIsNotAcceptedInLogin() {
        byte[] frame = PacketCodec.encode(
                new PlayerInputSBPacket(0, 0, 0, 0, 0, 0, 0, 1));

        assertThrows(PacketFormatException.class,
                () -> PacketCodec.decode(frame, ConnectionState.LOGIN, PacketFlow.SERVER_BOUND),
                "a client that has not said hello has no business moving a player");
    }

    @Test
    void loginAndPlayShareOneIdSpace() {
        /*
         * One sequence across every flow and state, not one per state — which is the easy
         * assumption and the wrong one. Login travelling first earns it nothing: its id is
         * where its identifier sorts, like everything else.
         */
        assertNotEquals(HelloSBPacket.SPEC.wireId(), PlayerInputSBPacket.SPEC.wireId());
        assertEquals(ConnectionState.LOGIN, HelloSBPacket.SPEC.state());
        assertEquals(ConnectionState.PLAY, PlayerInputSBPacket.SPEC.state());
    }

    @Test
    void aHelloCarriesTheSendersOwnTable() {
        assertEquals(PacketRegistry.fingerprint(), HelloSBPacket.of(8, false).packetTable(),
                "a client that announced somebody else's table could not be checked against");
    }

    private static Packet<?> roundTrip(Packet<?> packet, ConnectionState state, PacketFlow flow) {
        return PacketCodec.decode(PacketCodec.encode(packet), state, flow);
    }
}
