package engine.strata.server;

import engine.helios.physics.entity.EntityBody;
import engine.strata.common.network.Chat;
import engine.strata.common.network.Connection;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.context.ServerContext;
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
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.registries.EntityRegistry;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.ServerWorld;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkManager;
import engine.strata.common.world.chunk.ChunkPos;
import engine.strata.common.world.storage.ChunkTransfer;
import engine.strata.common.world.storage.WorldData;
import engine.strata.server.command.CommandException;
import engine.strata.server.command.CommandSource;
import engine.strata.server.command.source.PlayerCommandSource;
import engine.strata.server.network.ServerPlayerEntity;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * One connected player: the link to them, who they are in the world, and everything the
 * server does <em>for</em> them. An integrated server and a dedicated one differ in how
 * connections arrive and in nothing else, so all of it lives here.
 *
 * <p>A session begins in {@link ConnectionState#LOGIN} with no player and no world
 * presence; {@link #acceptLogin} settles that, and only then does anything stream. Being
 * the listener itself keeps the state machine and the packets it gates in one place.
 */
public final class PlayerSession implements ServerContext {

    private static final Logger LOG = CoreLogger.get(PlayerSession.class);

    /** Chunks sent per tick at most, so a burst cannot be encoded inside one tick. */
    private static final int CHUNK_SEND_BUDGET = 8;

    /**
     * Coarse sections sent per tick at most. Must stay well below the transport's whole
     * outbound queue: a budget larger than that lets one tick of distant terrain fill the
     * link and starve everything sharing the backpressure check behind it, including the
     * chunks the player is standing on.
     */
    private static final int LOD_SEND_BUDGET = 32;

    /**
     * Air positions carried by one packet. Batching bounds the frame count by
     * construction: the transport drops a peer with {@code OUTBOUND_CAPACITY} frames
     * unsent, and a joining player is owed every empty position around them at once, so
     * thousands of twelve-byte packets overrun it just as surely as expensive ones.
     */
    private static final int EMPTY_BATCH_SIZE = 512;

    /** Ticks a partial batch of air may wait for company — half a second at tick rate. */
    private static final int EMPTY_FLUSH_TICKS = 40;

    /**
     * Outbound frames beyond which this session sends the player nothing but their own
     * position. The per-tick budgets bound one tick's additions and not the backlog, so a
     * writer that falls behind for two ticks is dropped by the transport for a backlog its
     * sender never looked at. Well under the transport's own limit.
     */
    private static final int OUTBOUND_BACKPRESSURE = 192;

    /**
     * Outbound frames beyond which even chunk data stops. Deliberately close to the
     * transport's own limit: chunks are the last thing that should be given up, and
     * sharing one threshold with coarse terrain and air stops the ground under the player
     * arriving whenever either of those keeps the link busy.
     */
    private static final int CHUNK_BACKPRESSURE = 448;

    /**
     * Ticks between telling a client why it is being dropped and dropping it. Zero loses
     * the race: {@code send} hands the frame to a writer thread, and closing the socket in
     * the next statement usually wins.
     */
    private static final int DISCONNECT_GRACE_TICKS = 1;

    /**
     * Ticks that must pass between two lines from this player. Chat is the cheapest packet
     * a client can send and the most expensive one a server can be made to broadcast, so
     * the cost is bounded at the source rather than after the multiplication.
     */
    private static final int CHAT_COOLDOWN_TICKS = 10;

    private final Server server;
    private final ServerWorld world;
    private final Connection<ServerContext> connection;
    private final LodSectionService lodSections;

    /** Chunks already sent whole to this player; their later changes travel as updates. */
    private final Set<Long> sentChunks = new HashSet<>();

    /**
     * Chunks this player has been told about and not yet sent, nearest first.
     *
     * <p>Order is load-bearing: this drains at a fixed budget per tick, so the front of it
     * is what the player sees first, and the chunk they are standing on arriving late is a
     * fall through the floor. A set rather than a queue because a rescan re-offers
     * everything still pending, and duplicates would be sent twice and counted once.
     */
    private final Set<Long> pendingChunks = new LinkedHashSet<>();

    /** Positions found to be pure air and not yet announced to this player. */
    private final Set<Long> pendingEmpty = new LinkedHashSet<>();

    /** Air positions already announced, so a rescan does not re-queue most of the sky. */
    private final Set<Long> sentEmpty = new HashSet<>();

    /**
     * The chunk this player was in when their surroundings were last scanned, so the scan
     * runs on crossing a boundary rather than every tick. {@link Long#MIN_VALUE} until the
     * first one.
     */
    private long lastScanChunk = Long.MIN_VALUE;

    /**
     * The other players this session has told its client about, by entity id. Nothing else
     * remembers what this client has been told, so each tick's diff is taken against it.
     */
    private final Set<Integer> announcedPlayers = new HashSet<>();

    private ServerPlayerEntity player;

    /** Air packets sent, and the positions they carried, both cumulative. */
    private int emptyRunsSent;
    private int emptyPositionsSent;

    /** Ticks the current partial batch of air has been waiting. */
    private int ticksSinceEmptyFlush;

    /** Ticks left before a refused session is closed, or {@code -1} if it is not. */
    private int closeIn = -1;

    private int ticksSinceChat = CHAT_COOLDOWN_TICKS;

    /** This session as a command source; level zero until identity says otherwise. */
    private CommandSource commandSource;

    PlayerSession(Server server, ServerWorld world, Transport transport,
                  LodSectionService lodSections) {
        this.server = server;
        this.world = world;
        this.lodSections = lodSections;
        this.connection = new Connection<>(transport, PacketFlow.SERVER_BOUND);
        this.connection.setState(ConnectionState.LOGIN);
    }

    // ===============================================================
    // Login
    // ===============================================================

    /**
     * Admits this connection to the world. Whether it should be admitted is settled by the
     * hello packet before this runs — the compatibility gate belongs with the claims it
     * checks, not with the session that acts on the answer.
     */
    @Override
    public void acceptLogin(int viewDistanceChunks, boolean lodAligned) {
        if (player != null) {
            LOG.warn("A second hello on a joined session; ignored");
            return;
        }

        WorldData worldData = server.storage().worldData();
        this.player = new ServerPlayerEntity(EntityRegistry.PLAYER, world);
        this.player.setPosition(worldData.spawnX(), worldData.spawnY(), worldData.spawnZ());
        world.addPlayer(player);

        /*
         * How much world to keep loaded is the client's to ask for and the server's to
         * honour, so it arrives with the hello rather than as a call from a client object
         * that happens to share this process.
         */
        server.onPlayerJoined(this, viewDistanceChunks, lodAligned);

        connection.send(new LoginSuccessCBPacket(
                world.getWorldName(), world.getSeed(),
                worldData.spawnX(), worldData.spawnY(), worldData.spawnZ(),
                server.currentTick()));
        connection.setState(ConnectionState.PLAY);
        LOG.info("A player joined '{}' at view distance {}",
                world.getWorldName(), viewDistanceChunks);
    }

    /**
     * Tells the far end why, and closes a tick later. Advisory even so: a link that has
     * already broken drops this with everything else.
     */
    @Override
    public void disconnect(String reason) {
        LOG.info("{}", reason);
        if (connection.isOpen() && connection.state() == ConnectionState.LOGIN) {
            connection.send(new DisconnectCBPacket(reason));
        }
        closeIn = DISCONNECT_GRACE_TICKS;
    }

    // ===============================================================
    // The tick
    // ===============================================================

    /**
     * Queues everything already in the world that this player should have. Called once, at
     * login: {@link #offerChunk} only ever hears about chunks that have just <em>become</em>
     * available, so a player joining an already-generated world would be sent no terrain.
     */
    void sendExistingWorld() {
        if (player == null) {
            return;
        }
        scanSurroundings();
        LOG.info("Queued {} existing chunk(s) for a joining player", pendingChunks.size());
    }

    /**
     * Queues anything already loaded and in range that this player has not been sent. Run
     * at login and on every chunk-boundary crossing, because terrain another player loaded
     * first generates no offer, and a player walking into somewhere already explored would
     * be sent nothing.
     *
     * <p>{@link #sentChunks} keeps the rescan cheap: one set lookup per chunk in the
     * volume, on a boundary crossing rather than per tick.
     */
    private void scanSurroundings() {
        ChunkManager chunks = world.getChunkManager();
        Vec3d pos = player.getPosition();
        int cx = Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE);
        int cy = Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE);
        int cz = Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE);
        /*
         * As far as the volume reaches, not as far as the render distance: the two differ
         * once the volume is snapped to the section grid, and a box built from the render
         * distance leaves the outermost ring of sections unvisited.
         */
        int reach = chunks.fullDetailScanRadius();

        List<Long> found = new ArrayList<>();
        List<Long> air = new ArrayList<>();
        int inVolume = 0;
        int loaded = 0;
        int alreadySent = 0;
        int unaccounted = 0;

        /*
         * Walks this player's volume rather than every loaded chunk and every known air
         * position. Same answer, but those sets grow with the world and with every other
         * player in it while the volume does not, and this runs on the tick thread several
         * times a second while somebody is flying.
         */
        for (int y = cy - reach; y <= cy + reach; y++) {
            for (int z = cz - reach; z <= cz + reach; z++) {
                for (int x = cx - reach; x <= cx + reach; x++) {
                    if (!chunks.isWithinRenderVolumeOf(x, y, z,
                            pos.getX(), pos.getY(), pos.getZ())) {
                        continue;
                    }
                    inVolume++;
                    long key = ChunkPos.pack(x, y, z);
                    if (chunks.isEmptyChunk(x, y, z)) {
                        if (!sentEmpty.contains(key)) {
                            air.add(key);
                        }
                        continue;
                    }
                    if (sentChunks.contains(key)) {
                        alreadySent++;
                        continue;
                    }
                    Chunk chunk = chunks.getChunk(x, y, z);
                    if (chunk == null) {
                        // In this player's volume and the world has nothing there at all:
                        // not a chunk, not a known-empty position, and never sent.
                        unaccounted++;
                    } else {
                        loaded++;
                        if (chunk.isGenerated()) {
                            found.add(key);
                        }
                    }
                }
            }
        }

        /*
         * The signal is a position the world cannot account for, not "found nothing" —
         * a settled session has everything already, so every counter reads zero on the
         * healthiest case.
         */
        if (unaccounted > 0) {
            LOG.warn("Scan at chunk [{}, {}, {}] reach {}: {} of {} position(s) in this "
                            + "player's volume are missing from the world entirely "
                            + "({} loaded, {} already sent); world holds {} chunk(s)",
                    cx, cy, cz, reach, unaccounted, inVolume, loaded, alreadySent,
                    chunks.getTotalChunks());
        }

        found.sort(Comparator.comparingLong(this::distanceSquared));
        pendingChunks.addAll(found);

        /*
         * Grouped by column and then by height, so consecutive entries are consecutive
         * chunks of one column and the run extension in streamEmptyChunks finds them. The
         * distance pass runs first and the sort is stable, so nearer columns still go out
         * before farther ones.
         */
        air.sort(Comparator.comparingLong(this::distanceSquared));
        air.sort(Comparator
                .<Long>comparingInt(ChunkPos::unpackX)
                .thenComparingInt(ChunkPos::unpackZ)
                .thenComparingInt(ChunkPos::unpackY));
        pendingEmpty.addAll(air);
    }

    /** Rescans when the player has moved into a different chunk. */
    private void scanIfMoved() {
        Vec3d pos = player.getPosition();
        long here = ChunkPos.pack(
                Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE));
        if (here == lastScanChunk) {
            return;
        }
        lastScanChunk = here;
        scanSurroundings();
    }

    /**
     * Offers a chunk that has just become available. Called on the server thread, once per
     * chunk, for every session — each decides whether it is theirs to send.
     *
     * <p>Range is tested when the chunk is offered <em>and</em> again when it is sent,
     * because a player moves in between and a queue built for where they were is a queue
     * of chunks behind them.
     */
    void offerChunk(long key) {
        if (player == null || sentChunks.contains(key) || !inRange(key)) {
            return;
        }
        pendingChunks.add(key);
    }

    /** Offers a position found to be pure air, on the same terms as {@link #offerChunk}. */
    void offerEmptyChunk(long key) {
        if (player == null || sentEmpty.contains(key) || !inRange(key)) {
            return;
        }
        pendingEmpty.add(key);
    }

    /**
     * Whether a chunk belongs in this player's view. Asks the chunk manager rather than
     * deciding here: the resident volume is a section-snapped cube while coarse LOD is
     * active and an ellipsoid otherwise, and an approximation of either shape leaves the
     * chunks between the two loaded on the server and never offered.
     */
    private boolean inRange(long key) {
        Vec3d pos = player.getPosition();
        return world.getChunkManager().isWithinRenderVolumeOf(
                ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key),
                pos.getX(), pos.getY(), pos.getZ());
    }

    /** Squared chunk distance from this player, for ordering what to send first. */
    private long distanceSquared(long key) {
        Vec3d pos = player.getPosition();
        long dx = ChunkPos.unpackX(key) - Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE);
        long dy = ChunkPos.unpackY(key) - Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE);
        long dz = ChunkPos.unpackZ(key) - Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE);
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * Drains what has arrived. Called on the server thread, before the world ticks.
     *
     * <p>A refused session hears nothing further, including a hello that may already be
     * queued — handling it would spawn a player into the world for a session that has
     * already been told to go away.
     */
    void receive() {
        if (closeIn >= 0) {
            return;
        }
        connection.tick(this);
    }

    /** Sends what changed. Called on the server thread, after the world ticks. */
    void publish() {
        if (closeIn >= 0 && closeIn-- == 0) {
            connection.close();
            return;
        }
        if (player == null) {
            return;
        }
        if (ticksSinceChat < CHAT_COOLDOWN_TICKS) {
            ticksSinceChat++;
        }
        scanIfMoved();
        /*
         * Chunks yield only when the link is nearly full; air and coarse sections back off
         * far sooner, since neither is worth delaying the ground for. Positions — this
         * player's and everyone else's — go every tick regardless: they are small frames,
         * and withholding them is what prediction reads as the server having stopped
         * answering.
         */
        if (connection.outboundDepth() < CHUNK_BACKPRESSURE) {
            streamChunks();
        }
        if (connection.outboundDepth() < OUTBOUND_BACKPRESSURE) {
            streamEmptyChunks();
            streamLodSections();
        }
        sendPlayerPosition();
        streamOtherPlayers();
    }

    /** Sends chunks this player does not have yet, nearest first and within budget. */
    private void streamChunks() {
        int sent = 0;
        Iterator<Long> it = pendingChunks.iterator();
        while (sent < CHUNK_SEND_BUDGET && it.hasNext()) {
            long key = it.next();
            it.remove();
            if (!sentChunks.add(key)) {
                continue;
            }
            Chunk chunk = world.getChunkManager().getChunk(
                    ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key));
            if (chunk == null || !chunk.isGenerated()) {
                sentChunks.remove(key);
                continue;
            }
            /*
             * Whatever this position claimed to be, it is a chunk now. Dropping the air
             * claim stops a later batch contradicting the data sent here, and lets the
             * position be announced as air again if it ever becomes air.
             */
            pendingEmpty.remove(key);
            sentEmpty.remove(key);
            connection.send(new ChunkDataCBPacket(
                    ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key),
                    ChunkTransfer.encode(chunk)));
            sent++;
        }
    }

    /** Sends positions found to be pure air, in batches of at most {@link #EMPTY_BATCH_SIZE}. */
    private void streamEmptyChunks() {
        if (pendingEmpty.isEmpty()) {
            ticksSinceEmptyFlush = 0;
            return;
        }
        /*
         * Air accumulates for a few ticks before it goes: it arrives a handful of positions
         * per tick as the generator works outward, so sending every tick fills about
         * eleven slots of a packet that holds five hundred. The wait costs a fraction of a
         * second on information that says a volume is empty.
         */
        if (pendingEmpty.size() < EMPTY_BATCH_SIZE
                && ++ticksSinceEmptyFlush < EMPTY_FLUSH_TICKS) {
            return;
        }
        ticksSinceEmptyFlush = 0;
        ChunkManager chunks = world.getChunkManager();
        List<Long> batch = new ArrayList<>(Math.min(pendingEmpty.size(), EMPTY_BATCH_SIZE));
        Iterator<Long> it = pendingEmpty.iterator();
        while (it.hasNext() && batch.size() < EMPTY_BATCH_SIZE) {
            long key = it.next();
            it.remove();
            /*
             * Re-established at the moment of sending, not when it was queued. "This is
             * air" is destructive on the client — it drops whatever chunk is there and
             * records a bare key — so a position that has become real terrain since it was
             * queued would delete the chunk the client had just been sent.
             */
            if (!chunks.isEmptyChunk(ChunkPos.unpackX(key), ChunkPos.unpackY(key),
                    ChunkPos.unpackZ(key))) {
                sentEmpty.remove(key);
                continue;
            }
            if (sentEmpty.add(key)) {
                batch.add(key);
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        connection.send(new EmptyChunksCBPacket(List.copyOf(batch)));
        emptyRunsSent++;
        emptyPositionsSent += batch.size();
    }

    /**
     * Sends finished coarse sections. One request gets one answer, and an all-air section
     * is an answer — it says the volume is finished rather than pending. Nothing is tracked
     * as sent, so a client asking again simply gets it again.
     */
    private void streamLodSections() {
        for (int sent = 0; sent < LOD_SEND_BUDGET; sent++) {
            LodSectionService.Result result = lodSections.poll(this);
            if (result == null) {
                return;
            }
            if (result.isEmpty()) {
                connection.send(new EmptyLodSectionCBPacket(
                        result.level(), result.x(), result.y(), result.z()));
            } else {
                connection.send(new LodSectionCBPacket(
                        result.level(), result.x(), result.y(), result.z(), result.voxels()));
            }
        }
    }

    /**
     * Sends this player's authoritative state. The velocity comes from the body rather than
     * the entity's wish: the client knows what it asked for, but not the momentum the
     * solver accumulated from it.
     */
    private void sendPlayerPosition() {
        Vec3d pos = player.getPosition();
        EntityBody body = world.getPhysicsManager().bodyOf(player);
        connection.send(new PlayerPositionCBPacket(
                pos.getX(), pos.getY(), pos.getZ(),
                player.getHeadYaw(), player.getHeadPitch(),
                body == null ? 0.0 : body.getVelX(),
                body == null ? 0.0 : body.getVelY(),
                body == null ? 0.0 : body.getVelZ(),
                player.isOnGround(), player.lastSequence(),
                server.currentTick()));
    }

    /**
     * Tells this client who else is in view, and where they are — a diff against
     * {@link #announcedPlayers} rather than a broadcast, so each session decides what its
     * own player can see. Anything decided centrally would be deciding it once for
     * everyone, which is how a second player ends up served the first one's world.
     *
     * <p>A player who left the server needs no special case: their session is gone from
     * the list, so the next diff retires them exactly as walking out of view would.
     */
    private void streamOtherPlayers() {
        Set<Integer> inView = new HashSet<>();
        for (PlayerSession other : server.sessions()) {
            if (other == this || !other.hasJoined()) {
                continue;
            }
            ServerPlayerEntity seen = other.player();
            if (!canSee(seen)) {
                continue;
            }
            inView.add(seen.getId());
            Vec3d pos = seen.getPosition();
            if (announcedPlayers.add(seen.getId())) {
                connection.send(new AddPlayerCBPacket(seen.getId(),
                        pos.getX(), pos.getY(), pos.getZ(),
                        seen.getHeadYaw(), seen.getHeadPitch()));
                continue;
            }
            connection.send(new PlayerMovedCBPacket(seen.getId(),
                    pos.getX(), pos.getY(), pos.getZ(),
                    seen.getHeadYaw(), seen.getHeadPitch(), seen.isOnGround()));
        }

        Iterator<Integer> announced = announcedPlayers.iterator();
        while (announced.hasNext()) {
            int entityId = announced.next();
            if (inView.contains(entityId)) {
                continue;
            }
            announced.remove();
            connection.send(new RemovePlayerCBPacket(entityId));
        }
    }

    /**
     * Whether this session's player can see another — the chunk rule, not a second one.
     * Somebody is in view when the chunk they stand in is, which is already reconciled
     * against everything else this session sends and against what the client keeps
     * resident.
     */
    private boolean canSee(ServerPlayerEntity other) {
        Vec3d pos = other.getPosition();
        return world.getChunkManager().isWithinRenderVolumeOf(
                Math.floorDiv((int) Math.floor(pos.getX()), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(pos.getY()), Chunk.SIZE),
                Math.floorDiv((int) Math.floor(pos.getZ()), Chunk.SIZE),
                player.getPosition().getX(), player.getPosition().getY(),
                player.getPosition().getZ());
    }

    /**
     * Forgets chunks that have left the world, and chunks that have left this player's
     * view. A client unloads as it walks away exactly as the server does and never says
     * so, and a position still recorded as sent is skipped for good — so without this,
     * walking away and back leaves a permanent hole.
     */
    void forgetUnloadedChunks() {
        ChunkManager chunks = world.getChunkManager();
        sentChunks.removeIf(key -> chunks.getChunk(
                ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key)) == null);
        sentEmpty.removeIf(key -> !chunks.isEmptyChunk(
                ChunkPos.unpackX(key), ChunkPos.unpackY(key), ChunkPos.unpackZ(key)));

        if (player != null) {
            sentChunks.removeIf(key -> !inRange(key));
            sentEmpty.removeIf(key -> !inRange(key));
        }
    }

    /** Tells this player about a block that changed, whoever changed it. */
    void sendBlockUpdate(BlockPos pos, int stateId) {
        if (player == null || !connection.isOpen()) {
            return;
        }
        connection.send(new BlockUpdateCBPacket(
                pos.getX(), pos.getY(), pos.getZ(), stateId));
    }

    // ===============================================================
    // What a packet may do here
    // ===============================================================

    @Override
    public ServerWorld world() {
        return world;
    }

    @Override
    public ServerPlayerEntity player() {
        return player;
    }

    @Override
    public void queueInput(PlayerInputSBPacket input) {
        if (player != null) {
            player.enqueueInput(input);
        }
    }

    /**
     * Chat or a command, classified here rather than on the client, so a modified client
     * cannot send a command dressed as chat to dodge the permission check, nor chat
     * dressed as a command to reach one.
     */
    @Override
    public void say(String line) {
        if (player == null) {
            return;
        }
        String clean = Chat.sanitise(line);
        if (clean.isEmpty()) {
            return;
        }
        if (ticksSinceChat < CHAT_COOLDOWN_TICKS) {
            sendSystemMessage("You are doing that too quickly.");
            return;
        }
        ticksSinceChat = 0;

        if (clean.startsWith("/")) {
            runCommand(clean.substring(1));
            return;
        }
        server.broadcastChat(displayName(), clean);
    }

    private void runCommand(String command) {
        try {
            server.commands().execute(command, commandSource(), server);
        } catch (CommandException refused) {
            sendSystemMessage(refused.describe(command));
        } catch (RuntimeException failed) {
            LOG.error("Command '{}' from {} failed", command, displayName(), failed);
            sendSystemMessage("That command failed.");
        }
    }

    private CommandSource commandSource() {
        if (commandSource == null) {
            commandSource = new PlayerCommandSource(this);
        }
        return commandSource;
    }

    /**
     * What to call this player: a uuid prefix until identity gives them a name, and the one
     * place that changes when it does. The name travels already computed, so no client
     * holds the rule for turning an id into one.
     */
    public String displayName() {
        return player == null ? "?" : "Player-" + player.getUuid().toString().substring(0, 8);
    }

    /** Says something to this player alone. */
    public void sendSystemMessage(String text) {
        if (connection.isOpen() && connection.state() == ConnectionState.PLAY) {
            connection.send(new SystemMessageCBPacket(Chat.sanitise(text)));
        }
    }

    /** Shows this player something somebody said. */
    void sendChat(String sender, String text) {
        if (connection.isOpen() && connection.state() == ConnectionState.PLAY) {
            connection.send(new ChatMessageCBPacket(sender, text));
        }
    }

    @Override
    public void requestLodSection(int level, int x, int y, int z) {
        if (player != null) {
            lodSections.request(this, level, x, y, z);
        }
    }

    // ===============================================================
    // Access
    // ===============================================================

    public boolean isOpen() {
        return connection.isOpen();
    }

    boolean hasJoined() {
        return player != null;
    }

    void close() {
        connection.close();
    }

    /** What this session's input stream did, for the shutdown log. */
    String inputSummary() {
        return player == null ? "never joined" : player.inputSummary();
    }

    /**
     * What this session was served, for the shutdown log. Per session rather than per
     * server: two players each being sent a world is indistinguishable from one being sent
     * two worlds unless the counts are reported separately.
     */
    String streamSummary() {
        return player == null
                ? "never joined"
                : sentChunks.size() + " chunk(s) sent, " + pendingChunks.size()
                        + " queued, " + emptyPositionsSent + " air position(s) in "
                        + emptyRunsSent + " run(s), " + pendingEmpty.size() + " queued";
    }
}
