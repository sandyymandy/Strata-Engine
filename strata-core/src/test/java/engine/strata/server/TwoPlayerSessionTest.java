package engine.strata.server;

import engine.strata.api.instance.InstancePaths;
import engine.strata.common.network.Connection;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.context.ChatSink;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.context.LodSink;
import engine.strata.common.network.context.RemotePlayers;
import engine.strata.common.network.context.WorldSink;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketRegistry;
import engine.strata.common.network.packet.Packets;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.serverbound.ChatSBPacket;
import engine.strata.common.network.packet.serverbound.HelloSBPacket;
import engine.strata.common.network.packet.serverbound.LodRequestSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.network.transport.MemoryTransport;
import engine.strata.common.network.transport.SocketTransport;
import engine.strata.common.testsupport.TestRegistries;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.ServerTick;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkPos;
import engine.strata.server.network.ServerPlayerEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

// ===============================================================
// TwoPlayerSessionTest
// ===============================================================

/**
 * What only two players in one world can show.
 *
 * <p>Every streaming defect of this phase &mdash; the starved chunk delivery, the rescan
 * bounded a ring short, the sent-state that never expired, the unload with no hysteresis
 * &mdash; was found by a person running two clients, because one player collapses every
 * multi-player path to its single-player case. A shared queue drained by the first caller
 * looks correct with one caller. A residency rule that keeps what "the player" can see is
 * right when there is one player. None of it is subtle once a second session exists, and
 * none of it is reachable without one.
 *
 * <p><strong>Real sockets, not the loopback.</strong> {@code MemoryTransport} reports an
 * outbound depth of zero, so a session running over it takes the unthrottled branch of
 * every backpressure decision it makes. A dedicated server on an ephemeral port with two
 * socket clients is the path a player actually runs, and the only one where those
 * branches are exercised at all.
 *
 * <p>Both players spawn at the same point and are put into flight on their first input,
 * which holds them still. Falling is not wrong, but a player whose position changes every
 * tick makes every assertion about "the chunks around them" a race against gravity.
 */
final class TwoPlayerSessionTest {

    /**
     * Small on purpose. The volume is cubic in this number and the world is generated for
     * real, so the difference between two and eight is the difference between a test that
     * runs and one nobody waits for.
     */
    private static final int VIEW_DISTANCE_CHUNKS = 2;

    /** A second's worth of ticks, used as the bound on two clients reading one clock. */
    private static final long TICKS_PER_SECOND = (long) ServerTick.TICKS_PER_SECOND;

    /** Generous: real generation, real sockets, and whatever the machine is also doing. */
    private static final long TIMEOUT_MS = 60_000;

    private static final int CONNECT_TIMEOUT_MS = 5_000;

    /**
     * Milliseconds between steering inputs.
     *
     * <p>The wait loop spins far faster than the server consumes inputs, and a session
     * that sent one every pass would overflow the reorder buffer and have most of them
     * dropped. Roughly the tick period keeps the queue near the depth it is tuned for.
     */
    private static final long STEER_INTERVAL_MS = 12;

    /** Far enough outside a two-chunk view that no hysteresis ring reaches back to spawn. */
    private static final double AWAY_DISTANCE = 240.0;

    /**
     * Yaw that faces {@code +X}.
     *
     * <p>Flight takes its direction from the head, and the forward vector is
     * {@code (sin(-yaw), cos(-yaw))}, so this is the angle at which the forward axis alone
     * moves a player along X and its sign chooses the direction.
     */
    private static final float FACING_POSITIVE_X = -90.0f;

    @TempDir
    Path instance;

    private DedicatedServer server;
    private final List<TestClient> clients = new ArrayList<>();

    // ===============================================================
    // Fixture
    // ===============================================================

    @BeforeEach
    void openAServer() {
        TestRegistries.install();
        InstancePaths.install(instance, instance.resolve("shaders"), instance.resolve("saves"));

        /* Port 0: the operating system picks one, so two of these can run at once and
         * neither collides with whatever else holds 25566 on this machine. */
        server = new DedicatedServer(new ServerConfig("127.0.0.1", 0, "TwoPlayers", 4242L));
        server.start();
    }

    @AfterEach
    void closeEverything() {
        for (TestClient client : clients) {
            client.close();
        }
        if (server != null) {
            server.stop();
        }
    }

    // ===============================================================
    // Delivery
    // ===============================================================

    /**
     * The shared remesh queue: it is drained once per tick by the server and offered to
     * every session, so both players are told about the same chunk. Drained inside a
     * session instead, the first to tick took each entry and the second was served a
     * world with holes that never filled.
     *
     * <p>Both clients join before generation has finished, which is the case that goes
     * through the offer queue at all. A player joining a settled world is served by the
     * login scan instead, which is a different path.
     */
    @Test
    void bothPlayersAreSentTheChunksAroundThem() {
        TestClient first = join();
        TestClient second = join();
        freeze(first);
        freeze(second);

        Set<Long> core = volumeAround(first.spawnChunk(), 1);
        await("both players account for every position around spawn",
                () -> first.accountsForAll(core) && second.accountsForAll(core));

        assertTrue(first.chunkCount() > 0, "a player who was sent no terrain was not served");
        assertTrue(second.chunkCount() > 0,
                "the second player was served nothing, which is the shared queue again");
    }

    /**
     * Coarse sections carry their requester, and the result comes back to them.
     *
     * <p>The service put results on one queue and whichever session polled first took
     * them, so a second player was served the first one's distant terrain. That is the
     * defect the dedicated server's one-player cap existed to keep visible.
     */
    @Test
    void coarseSectionsGoToTheSessionThatAskedForThem() {
        TestClient first = join();
        TestClient second = join();
        freeze(first);
        freeze(second);

        first.send(new LodRequestSBPacket(1, 0, 0, 0));
        second.send(new LodRequestSBPacket(1, 4, 0, 4));

        await("each player receives the section it asked for",
                () -> first.hasSection(1, 0, 0, 0) && second.hasSection(1, 4, 0, 4));

        refute(first.hasSection(1, 4, 0, 4),
                "the first player was served a section only the second asked for");
        refute(second.hasSection(1, 0, 0, 0),
                "the second player was served a section only the first asked for");
    }

    // ===============================================================
    // Leaving
    // ===============================================================

    /**
     * A session that goes releases what was held for it: its body leaves the world, and
     * everyone still connected is told to stop holding it.
     *
     * <p>Until connections could close while the server ran, nothing exercised this and
     * a departed player stayed in the world forever &mdash; still ticked, still stepped,
     * and still counted as online.
     */
    @Test
    void aSessionThatLeavesReleasesItsPlayer() {
        TestClient staying = join();
        TestClient leaving = join();
        freeze(staying);
        freeze(leaving);

        await("each player has been told about the other",
                () -> staying.otherPlayerCount() == 1 && leaving.otherPlayerCount() == 1);
        int departing = leaving.playerId();

        leaving.close();

        await("the world lets go of the player that left",
                () -> server.world().players().size() == 1);
        await("the player still connected is told to forget them",
                () -> staying.hasForgotten(departing));
        assertEquals(0, staying.otherPlayerCount(),
                "nobody is left to see, so nothing should still be announced");
    }

    /**
     * Sent-state expires with the view, so walking away and back is served again.
     *
     * <p>"Sent" used to be permanent: a chunk was forgotten only when the <em>server</em>
     * dropped it, and a client dropping its own copy was never mentioned again. Once a
     * session's streaming had cycled through an area, that area was gone for the life of
     * the session.
     *
     * <p>Two players is what makes this a test of the view rather than of unloading. The
     * one that stays keeps the terrain resident &mdash; residency is the union of every
     * player's volume &mdash; so the chunk never leaves the world. Only the traveller's
     * view of it does, which is exactly the state that used to be unrecoverable.
     */
    @Test
    void aChunkThatLeftAPlayersViewIsSentAgainWhenTheyReturn() {
        TestClient staying = join();
        TestClient traveller = join();
        freeze(staying);
        freeze(traveller);

        await("the traveller has terrain to leave behind", () -> traveller.chunkCount() > 0);
        long revisited = traveller.anyChunk();
        assertEquals(1, traveller.timesReceived(revisited),
                "a chunk should arrive once before anybody has moved");

        flyTo(traveller, AWAY_DISTANCE);
        await("the chunk leaves the traveller's view",
                () -> !inViewOf(traveller, revisited));

        flyTo(traveller, 0.0);
        await("the chunk is sent again on the way back",
                () -> traveller.timesReceived(revisited) > 1);

        assertTrue(staying.chunkCount() > 0,
                "the player who never moved should still hold the terrain they were sent");
    }

    // ===============================================================
    // Seeing each other
    // ===============================================================

    /**
     * Each client holds an entity for the other player, and it follows them.
     *
     * <p>The packet table had twelve entries and not one of them carried an entity, so
     * two players in one world produced no packet, no entity, and nothing to draw.
     */
    @Test
    void eachPlayerIsToldAboutTheOtherAndWatchesThemMove() {
        TestClient first = join();
        TestClient second = join();
        freeze(first);
        freeze(second);

        await("each player has been told about exactly one other",
                () -> first.otherPlayerCount() == 1 && second.otherPlayerCount() == 1);

        assertEquals(second.playerId(), first.anyOtherPlayerId(),
                "the first player should have been told about the second, not about itself");
        assertEquals(first.playerId(), second.anyOtherPlayerId(),
                "the second player should have been told about the first, not about itself");

        double[] before = first.otherPlayerPosition(second.playerId());
        assertNotNull(before, "a player that was announced should have a position");

        flyTo(second, 60.0);
        await("the other player is seen to move", () -> {
            double[] now = first.otherPlayerPosition(second.playerId());
            return now != null && Math.abs(now[0] - before[0]) > 8.0;
        });
    }

    // ===============================================================
    // Chat and commands from inside the world
    // ===============================================================

    /** What one player types reaches the other, under a name the server chose. */
    @Test
    void whatOnePlayerSaysTheOtherHears() {
        TestClient first = join();
        TestClient second = join();
        freeze(first);
        freeze(second);

        first.send(new ChatSBPacket("hello there"));

        await("the other player hears it", () -> !second.heard().isEmpty());
        assertTrue(second.heard().get(0).endsWith(": hello there"),
                "the line should arrive as said: " + second.heard().get(0));
        assertFalse(second.heard().get(0).startsWith(":"),
                "a chat line needs somebody's name on it: " + second.heard().get(0));
    }

    /**
     * The permission split, over a real connection.
     *
     * <p>This is what the whole level scheme is for, and the first place a source other
     * than the console is asked. A player is level zero until identity says otherwise, so
     * a command that stops the server is out of reach.
     */
    @Test
    void aPlayerCannotStopTheServer() {
        TestClient player = join();
        freeze(player);

        player.send(new ChatSBPacket("/stop"));

        await("the server refuses", () -> !player.systemMessages().isEmpty());
        assertTrue(player.systemMessages().get(0).contains("not allowed"),
                "the refusal should say so: " + player.systemMessages().get(0));
        assertFalse(server.isStopRequested(),
                "a player must not be able to ask the server to stop");
    }

    /** And what a player may run, answers them rather than the console. */
    @Test
    void aPlayerCanRunACommandTheyAreAllowed() {
        TestClient player = join();
        freeze(player);

        player.send(new ChatSBPacket("/seed"));

        await("the answer comes back", () -> !player.systemMessages().isEmpty());
        assertTrue(player.systemMessages().get(0).contains("Seed:"),
                "expected the seed: " + player.systemMessages().get(0));
    }

    /**
     * A forged line, refused where it has to be. A client can send anything; what stops it
     * appearing as two lines in everyone else's chat is that the server strips it.
     */
    @Test
    void aPlayerCannotForgeALineInSomebodyElsesChat() {
        TestClient first = join();
        TestClient second = join();
        freeze(first);
        freeze(second);

        first.send(new ChatSBPacket("hi" + (char) 10 + "<Nobody> I never said this"));

        await("the other player hears something", () -> !second.heard().isEmpty());
        assertEquals(1, second.heard().size(), "one line was sent, so one should arrive");
        assertFalse(second.heard().get(0).indexOf((char) 10) >= 0,
                "a line break survived to the far end: " + second.heard().get(0));
    }

    // ===============================================================
    // Who may join
    // ===============================================================

    /**
     * A build holding a different set of packets is refused before it has a player.
     *
     * <p>Wire ids are sorted identifier order, so a table that differs by one entry
     * renumbers from there and every id past it decodes as the wrong packet. The version
     * number cannot see that: both ends report the same one.
     */
    @Test
    void aClientWithADifferentPacketTableIsRefused() {
        TestClient odd = new TestClient(server.port());
        clients.add(odd);
        odd.send(new HelloSBPacket(Packets.PROTOCOL_VERSION, VIEW_DISTANCE_CHUNKS, false,
                PacketRegistry.fingerprint() ^ 1L));

        await("the server says why it will not have them", () -> odd.refusal() != null);
        assertTrue(odd.refusal().contains("packet tables"),
                "the refusal has to name the problem: " + odd.refusal());
        assertEquals(0, server.world().players().size(),
                "a refused connection must not have spawned a player");
    }

    @Test
    void aClientSpeakingAnotherProtocolIsRefused() {
        TestClient old = new TestClient(server.port());
        clients.add(old);
        old.send(new HelloSBPacket(Packets.PROTOCOL_VERSION - 1, VIEW_DISTANCE_CHUNKS, false,
                PacketRegistry.fingerprint()));

        await("the server says why it will not have them", () -> old.refusal() != null);
        assertTrue(old.refusal().contains("protocol"),
                "the refusal has to name the problem: " + old.refusal());
        assertEquals(0, server.world().players().size(),
                "a refused connection must not have spawned a player");
    }

    // ===============================================================
    // Driving a client
    // ===============================================================

    // ===============================================================
    // The shared tick
    // ===============================================================

    @Test
    void aJoiningClientIsToldWhatTickItIs() {
        /*
         * Against a server that has genuinely been running, so this is the counter and
         * the wire together rather than either alone. A client that had to count up from
         * zero would be wrong by however long the server had been up, and would stay
         * wrong until something corrected it.
         */
        TestClient client = join();

        assertTrue(client.joinedAtTick() > 0,
                "the login carried tick " + client.joinedAtTick()
                        + ", which is not a server that has ticked");
    }

    @Test
    void everyAuthoritativePositionCarriesTheTickItWasSentOn() {
        TestClient client = join();
        freeze(client);

        await("a position arrives", () -> client.lastServerTick() > 0);
        long first = client.lastServerTick();

        await("and a later one carries a later tick",
                () -> client.lastServerTick() > first);
    }

    @Test
    void twoClientsAreToldTheSameClock() {
        /*
         * One counter, not one per session. Two clients whose clocks came from different
         * places would have nothing to hold a cutscene together with, which is the case
         * section 10 exists for.
         */
        TestClient first = join();
        TestClient second = join();
        freeze(first);
        freeze(second);

        await("both have heard a position",
                () -> first.lastServerTick() > 0 && second.lastServerTick() > 0);

        long gap = Math.abs(first.lastServerTick() - second.lastServerTick());
        assertTrue(gap < TICKS_PER_SECOND,
                "the two were told ticks " + gap + " apart, which is not one clock");
    }

    /**
     * Connects, says hello, waits for the world, and notes which player is this one's.
     *
     * <p>The protocol never tells a client its own entity id &mdash; it has no use for
     * one, since everything about itself arrives on packets that name nobody. The test
     * needs one to assert against, and takes it from the world at the moment this client
     * is the most recent to join.
     */
    private TestClient join() {
        TestClient client = new TestClient(server.port());
        clients.add(client);
        client.send(HelloSBPacket.of(VIEW_DISTANCE_CHUNKS, false));
        await("a client is let into the world", client::hasJoined);
        await("the world holds a player for every client so far",
                () -> server.world().players().size() == clients.size());

        List<ServerPlayerEntity> players = server.world().players();
        client.owns(players.get(players.size() - 1));
        return client;
    }

    /**
     * Puts a player into flight, which stops them falling.
     *
     * <p>Flight is a toggle and the flag is edge-detected by whoever samples the keys, so
     * this is sent once and never again. Every later input for this client leaves it
     * clear, or the player would drop out of the sky halfway through a test.
     */
    private void freeze(TestClient client) {
        client.input(0.0f, 0.0f, PlayerInputSBPacket.FLAG_TOGGLE_FLY);
        await("the player is flying", () -> client.player().isNoClip());
    }

    /**
     * Flies a player along X until they are within a block of the target, then holds them.
     *
     * <p>Sprint-flight covers well over a hundred blocks a second, so crossing a two-chunk
     * view and coming back is a second of wall clock rather than the minute walking it
     * would take.
     */
    private void flyTo(TestClient client, double targetX) {
        await("a player flies to X=" + targetX, () -> {
            double delta = targetX - client.player().getPosition().getX();
            if (Math.abs(delta) <= 1.0) {
                client.input(0.0f, FACING_POSITIVE_X, 0);
                return true;
            }
            client.steer(delta > 0 ? 1.0f : -1.0f, FACING_POSITIVE_X,
                    PlayerInputSBPacket.FLAG_SPRINT);
            return false;
        });
    }

    /** @return whether a chunk is still inside a player's render volume. */
    private boolean inViewOf(TestClient client, long key) {
        return server.world().getChunkManager().isWithinRenderVolumeOf(
                ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key),
                client.player().getPosition().getX(),
                client.player().getPosition().getY(),
                client.player().getPosition().getZ());
    }

    // ===============================================================
    // Waiting
    // ===============================================================

    /**
     * Pumps every client until a condition holds.
     *
     * <p>The pumping is the point: a client's packets are delivered from whatever thread
     * calls {@code tick}, and in a test that is this one. A wait that only slept would
     * hang forever with the answer sitting in the inbound queue.
     */
    private void await(String what, BooleanSupplier until) {
        long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        while (System.currentTimeMillis() < deadline) {
            for (TestClient client : clients) {
                client.pump();
            }
            if (until.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(2);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for " + what);
            }
        }
        fail("Timed out after " + TIMEOUT_MS + "ms waiting for " + what);
    }

    /** Fails with a reason of its own, which {@code assertFalse} cannot carry as clearly. */
    private static void refute(boolean condition, String reason) {
        if (condition) {
            fail(reason);
        }
    }

    private static Set<Long> volumeAround(long centre, int radius) {
        Set<Long> volume = new HashSet<>();
        int cx = ChunkPos.unpackX(centre);
        int cy = ChunkPos.unpackY(centre);
        int cz = ChunkPos.unpackZ(centre);
        for (int x = -radius; x <= radius; x++) {
            for (int y = -radius; y <= radius; y++) {
                for (int z = -radius; z <= radius; z++) {
                    volume.add(ChunkPos.pack(cx + x, cy + y, cz + z));
                }
            }
        }
        return volume;
    }

    // ===============================================================
    // TestClient
    // ===============================================================

    /**
     * A client with no window, no world and no renderer: a connection, and a record of
     * what came down it.
     *
     * <p>It never sends an input it was not told to, so a player is exactly where the
     * test put them.
     */
    private static final class TestClient
            implements ClientContext, RemotePlayers, LodSink, WorldSink, ChatSink {

        private final Connection<ClientContext> connection;

        /** How many times each chunk position arrived, which is the whole of the re-send test. */
        private final Map<Long, Integer> chunksReceived = new HashMap<>();

        private final Set<Long> emptyReceived = new HashSet<>();
        private final Set<String> sectionsReceived = new HashSet<>();

        /** Other players currently held, by entity id, with their last known position. */
        private final Map<Integer, double[]> others = new HashMap<>();

        private final Set<Integer> forgotten = new HashSet<>();
        private final List<String> heard = new ArrayList<>();
        private final List<String> systemMessages = new ArrayList<>();

        private LoginSuccessCBPacket login;
        private String refusal;
        private ServerPlayerEntity player;
        private int sequence;
        private long lastSteerAt;

        /** The tick stamped on the most recent authoritative position, or {@code -1}. */
        private long lastServerTick = -1;

        TestClient(int port) {
            SocketTransport transport;
            try {
                transport = SocketTransport.connect("127.0.0.1", port, CONNECT_TIMEOUT_MS);
            } catch (IOException unreachable) {
                throw new UncheckedIOException(
                        "Could not reach the test server",
                        unreachable);
            }
            this.connection = new Connection<>(transport, PacketFlow.CLIENT_BOUND);
            connection.setState(ConnectionState.LOGIN);
        }

        void send(Packet<?> packet) {
            connection.send(packet);
        }

        /**
         * Sends one input, at the next sequence.
         *
         * <p>Sequences must climb: the reorder buffer settles everything at or below what
         * it has already applied, so a repeated one is dropped as stale and the player
         * never moves.
         */
        void input(float forward, float yaw, int flags) {
            connection.send(new PlayerInputSBPacket(
                    forward, 0.0f, 0.0f, flags, yaw, 0.0f, 0, ++sequence));
        }

        /** The same, but no faster than the server consumes them. */
        void steer(float forward, float yaw, int flags) {
            long now = System.currentTimeMillis();
            if (now - lastSteerAt < STEER_INTERVAL_MS) {
                return;
            }
            lastSteerAt = now;
            input(forward, yaw, flags);
        }

        /**
         * Drains whatever has arrived, open or not.
         *
         * <p>Unconditional, as the real client's tick is. A refusal is the case that
         * proves why: the server sends the reason and closes the link straight after, so
         * guarding on the transport still being open loses the one packet that explains
         * what happened.
         */
        void pump() {
            connection.tick(this);
        }

        void close() {
            connection.close();
        }

        void owns(ServerPlayerEntity player) {
            this.player = player;
        }

        // ── What arrived ──────────────────────────────────────────────────────

        boolean hasJoined() {
            return login != null;
        }

        long joinedAtTick() {
            return login.serverTick();
        }

        long lastServerTick() {
            return lastServerTick;
        }

        String refusal() {
            return refusal;
        }

        /** @return this client's authoritative player, for asserting where it really is. */
        ServerPlayerEntity player() {
            return player;
        }

        int playerId() {
            return player.getId();
        }

        /** @return the chunk the world's spawn point sits in. */
        long spawnChunk() {
            return ChunkPos.pack(
                    Math.floorDiv((int) Math.floor(login.spawnX()), Chunk.SIZE),
                    Math.floorDiv((int) Math.floor(login.spawnY()), Chunk.SIZE),
                    Math.floorDiv((int) Math.floor(login.spawnZ()), Chunk.SIZE));
        }

        /**
         * Whether every position is accounted for as either terrain or known air.
         *
         * <p>The two together are what a complete volume looks like on a client. Asking
         * only about chunks would fail over any patch of sky, which above the surface is
         * most of one.
         */
        boolean accountsForAll(Set<Long> volume) {
            for (long key : volume) {
                if (!chunksReceived.containsKey(key) && !emptyReceived.contains(key)) {
                    return false;
                }
            }
            return true;
        }

        int chunkCount() {
            return chunksReceived.size();
        }

        long anyChunk() {
            return chunksReceived.keySet().iterator().next();
        }

        int timesReceived(long key) {
            return chunksReceived.getOrDefault(key, 0);
        }

        boolean hasSection(int level, int x, int y, int z) {
            return sectionsReceived.contains(sectionKey(level, x, y, z));
        }

        int otherPlayerCount() {
            return others.size();
        }

        int anyOtherPlayerId() {
            return others.keySet().iterator().next();
        }

        double[] otherPlayerPosition(int entityId) {
            return others.get(entityId);
        }

        List<String> heard() {
            return heard;
        }

        List<String> systemMessages() {
            return systemMessages;
        }

        boolean hasForgotten(int entityId) {
            return forgotten.contains(entityId);
        }

        private static String sectionKey(int level, int x, int y, int z) {
            return level + ":" + x + "," + y + "," + z;
        }

        // ── What a packet may do here ───────────────────────────

        @Override
        public WorldSink world() {
            return this;
        }

        @Override
        public LodSink lod() {
            return this;
        }

        @Override
        public ChatSink chat() {
            return this;
        }

        @Override
        public void said(String sender, String text) {
            heard.add(sender + ": " + text);
        }

        @Override
        public void system(String text) {
            systemMessages.add(text);
        }

        @Override
        public RemotePlayers players() {
            return this;
        }

        @Override
        public void joined(LoginSuccessCBPacket packet) {
            this.login = packet;
        }

        @Override
        public void refused(String reason) {
            this.refusal = reason;
        }

        @Override
        public void correctLocalPlayer(PlayerPositionCBPacket packet) {
            lastServerTick = packet.serverTick();
        }

        @Override
        public void acceptChunk(int x, int y, int z, byte[] payload) {
            chunksReceived.merge(ChunkPos.pack(x, y, z), 1, Integer::sum);
        }

        @Override
        public void acceptEmptyChunk(int x, int y, int z) {
            emptyReceived.add(ChunkPos.pack(x, y, z));
        }

        @Override
        public void setState(BlockPos pos, BlockState state) {
        }

        @Override
        public void acceptSection(int level, int x, int y, int z, short[] voxels) {
            sectionsReceived.add(sectionKey(level, x, y, z));
        }

        @Override
        public void acceptEmptySection(int level, int x, int y, int z) {
            sectionsReceived.add(sectionKey(level, x, y, z));
        }

        @Override
        public void spawn(int entityId, double x, double y, double z, float yaw, float pitch) {
            others.put(entityId, new double[] {x, y, z});
        }

        @Override
        public void move(int entityId, double x, double y, double z, float yaw, float pitch,
                         boolean onGround) {
            others.put(entityId, new double[] {x, y, z});
        }

        @Override
        public void remove(int entityId) {
            others.remove(entityId);
            forgotten.add(entityId);
        }
    }
}
