package engine.strata.client;

import engine.helios.rendering.addon.ShaderPack;
import org.lwjgl.glfw.GLFW;
import engine.helios.rendering.backend.RenderSurface;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import engine.helios.rendering.rendering.RenderEngineConfig;
import engine.helios.rendering.rendering.loop.EngineClock;
import engine.helios.rendering.rendering.loop.FrameLimiter;
import engine.helios.rendering.rendering.loop.FramerateCap;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.client.input.InputSystem;
import engine.strata.client.input.Keybinds;
import engine.strata.client.network.ClientPacketHandler;
import engine.strata.client.network.ClientPlayerEntity;
import engine.strata.client.network.ClientPrediction;
import engine.strata.client.network.PlayerInputSampler;
import engine.strata.client.render.Camera;
import engine.strata.client.render.MasterRenderer;
import engine.strata.client.render.MaterialRegistry;
import engine.strata.client.render.RenderPipeline;
import engine.strata.client.render.debug.DebugOverlay;
import engine.strata.client.render.debug.DebugRenderer;
import engine.strata.client.render.entity.ClientEntityView;
import engine.strata.client.render.entity.EntityGeometry;
import engine.strata.client.render.entity.EntityRenderStage;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.util.ServerTick;
import engine.strata.client.render.entity.model.EntityAsset;
import engine.strata.client.render.entity.model.EntityModelLoader;
import engine.strata.client.render.lod.LodManager;
import engine.strata.client.render.mesh.ChunkMeshBuilder;
import engine.strata.client.ui.GuiScale;
import engine.strata.client.ui.KeyStroke;
import engine.strata.client.ui.Panel;
import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.UiManager;
import engine.strata.client.ui.hud.ChatHud;
import engine.strata.common.network.Connection;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.context.ChatSink;
import engine.strata.common.network.context.ClientContext;
import engine.strata.common.network.context.LodSink;
import engine.strata.common.network.context.RemotePlayers;
import engine.strata.common.network.context.WorldSink;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.packet.clientbound.PlayerPositionCBPacket;
import engine.strata.common.network.packet.serverbound.ChatSBPacket;
import engine.strata.common.network.packet.serverbound.HelloSBPacket;
import engine.strata.common.network.packet.serverbound.LodRequestSBPacket;
import engine.strata.common.network.packet.serverbound.PlayerInputSBPacket;
import engine.strata.common.network.transport.MemoryTransport;
import engine.strata.common.network.transport.NetworkLatency;
import engine.strata.common.network.transport.SocketTransport;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.registries.BlockRegistry;
import engine.strata.common.registries.EntityRegistry;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.ClientWorld;
import engine.strata.common.world.block.Block;
import engine.strata.common.world.block.BlockMaterial;
import engine.strata.common.world.block.BlockState;
import engine.strata.common.world.block.model.BlockModelLoader;
import engine.strata.common.world.chunk.Chunk;
import engine.strata.common.world.chunk.ChunkPos;
import engine.strata.server.IntegratedServer;
import engine.strata.server.ServerConfig;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The client: the window, the renderer, a mirror of the world, and the connection to
 * whoever owns the real one.
 *
 * <p>Singleplayer is a client talking to a server that happens to share its process. The
 * world here is a {@link ClientWorld} filled by packets, and the {@link IntegratedServer}
 * on the other end of the loopback ticks the authoritative world on a thread of its own.
 * Nothing on this side reaches across. {@code -Dstrata.connect=host:port} joins a server
 * in another process instead, and changes one line of construction.
 *
 * <p>The player is the one thing this side moves for itself, and only ahead of an answer
 * it expects to agree with: the same input goes to the server, which decides
 * independently, and {@link ClientPrediction} reconciles the two. Everything else in the
 * world is held rather than computed.
 *
 * <p><b>Boot order is fixed and load-bearing:</b> engine and window, then materials baked
 * into the bindless table (so the first chunk mesh has valid indices), then the server and
 * the connection, then the mirror world and the renderer. The packet handler is built
 * after the renderer, because coarse terrain arrives as packets and is handed to the LOD
 * manager the renderer owns.
 */
public final class StrataClient {

    private static final Logger LOG = CoreLogger.get(StrataClient.class);

    private static StrataClient instance;

    private final ClientConfig settings = new ClientConfig();

    /**
     * How far, in chunks, terrain is drawn. A view setting: the renderer turns it into the
     * radius the server is asked to keep loaded.
     */
    private final int renderDistance = settings.renderDistance();

    /** How long to wait for a server to answer a hello before giving up. */
    private static final long LOGIN_TIMEOUT_MS = 15_000;

    /** How long to wait for a remote server to accept the socket before giving up. */
    private static final int CONNECT_TIMEOUT_MS = 10_000;

    private final HeliosRenderEngine engine;
    private final InputSystem input;
    private final MaterialRegistry materials;
    private final DebugRenderer debugRenderer;
    private final EntityModelLoader entityModels;
    private final EntityGeometry entityGeometry;
    private final EntityRenderStage entityStage;

    /**
     * This client's estimate of the server's tick, seeded at login and corrected on every
     * authoritative position that arrives.
     */
    private final ServerTick serverTick = new ServerTick();
    private final UiManager uiManager;
    private final ChatHud chat = new ChatHud(this::sendChat);

    /** The game's own screen, if one is showing. Chat draws over it either way. */
    private Panel gamePanel;

    /** Whether the cursor was released for the chat box, so the change is made once. */
    private boolean cursorReleasedForChat;

    // ── The server, and the wire to it ────────────────────────────────────────

    /** The server this client hosts, or {@code null} when it joined somebody else's. */
    private final IntegratedServer server;
    private final Connection<ClientContext> connection;
    private final ClientPacketHandler packets;
    private final ClientPrediction prediction;
    private final PlayerInputSampler sampler = new PlayerInputSampler();

    // ── What is drawn ─────────────────────────────────────────────────────────

    private final ClientWorld world;
    private final ClientPlayerEntity player;
    private final ChunkMeshBuilder mesher;
    private final Camera camera;
    private final MasterRenderer renderer;
    private final DebugOverlay debug;

    /**
     * Keys struck since the last frame, drained once and read by both the client and the
     * UI. Drained twice would mean whichever read second saw nothing.
     */
    private List<KeyStroke> strokes = List.of();

    /** Characters typed since the last frame, drained with the strokes and for the same reason. */
    private String typedText = "";

    private final EngineClock clock = new EngineClock();
    private final FrameLimiter frameLimiter = new FrameLimiter();
    private FramerateCap framerateCap = settings.framerateCap();

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Boots the client, and with it the server it will be talking to.
     *
     * @param shaderCacheDir where runtime-compiled SPIR-V is cached.
     */
    public StrataClient(Path shaderCacheDir) {
        instance = this;

        /*
         * Declared before anything is read, so "which formats does this build understand"
         * has an answer from the moment the engine is up.
         */
        AssetVersion.touch();

        RenderEngineConfig config = RenderEngineConfig.windowed("StrataEngine", 1280, 720);
        this.engine = HeliosRenderEngine.create(config, resolveResources(), shaderCacheDir);
        this.input = new InputSystem(engine.windowHandle());

        this.materials = new MaterialRegistry();
        // DebugRenderer must exist before bakeMaterials() so it can register its materials.
        this.debugRenderer = new DebugRenderer(engine, null);
        /*
         * Entity models register their materials during the bake for the same reason: a
         * model loaded afterwards is handed an index the GPU never received. The ones
         * needed at startup are read here; the rest wait for a rebake path that does not
         * exist yet.
         */
        this.entityModels = new EntityModelLoader(materials);
        EntityAsset playerAsset = entityModels.load(settings.playerModel());
        bakeMaterials();
        this.entityGeometry = new EntityGeometry(engine);
        if (playerAsset != null) {
            /* Outside any frame, which is the only time an upload is safe. */
            entityGeometry.upload(playerAsset);
        }

        // UI system resolves the white texture from the baked bindless table.
        this.uiManager = new UiManager(engine);
        uiManager.init();
        /*
         * A composite because chat is not a screen: it belongs over whatever screen is
         * showing rather than instead of it. The debug readout is not in here — it is a
         * developer surface with its own lifecycle, drawn by the renderer.
         */
        uiManager.setPanel(new Panel() {

            @Override
            public void input(UiInput in, UiBuilder ui) {
                chat.input(in, ui);
                /* A screen does not get the keys while the box has them. */
                if (!chat.isOpen() && gamePanel != null) {
                    gamePanel.input(in, ui);
                }
            }

            @Override
            public void render(UiBuilder ui) {
                if (gamePanel != null) {
                    gamePanel.render(ui);
                }
                chat.render(ui);
            }
        });

        String remote = System.getProperty("strata.connect");
        Transport link;
        if (remote == null || remote.isBlank()) {
            /*
             * The two ends of the link exist before either side does, which is why the
             * transport holds what is sent before its peer starts listening.
             */
            MemoryTransport.Pair pair = MemoryTransport.pair(configuredLatency());
            this.server = new IntegratedServer(
                    settings.worldName(), System.currentTimeMillis(), pair.server());
            link = pair.client();
        } else {
            /* Somebody else's world: nothing below this line can tell the difference. */
            this.server = null;
            link = connectTo(remote);
        }
        this.connection = new Connection<>(link, PacketFlow.CLIENT_BOUND);

        /*
         * The server ticks before the client has a world, because the world is what login
         * returns. View distance is a request this client makes over the connection like
         * any other, so nothing is passed in here.
         */
        if (server != null) {
            server.start();
        }
        LoginSuccessCBPacket joined = login();
        /*
         * Seeded from the server's own value rather than counted from zero: an estimate
         * starting at nothing is wrong for as long as it takes to ease across however long
         * the server has been up, and everything timed is wrong with it.
         */
        serverTick.set(joined.serverTick());

        this.world = new ClientWorld(joined.worldName(), joined.seed());
        /*
         * Placed where the server said, rather than at a guess the first position packet
         * then corrects: the client does not know where its player is until it is told.
         */
        this.player = new ClientPlayerEntity(EntityRegistry.PLAYER, world);
        this.player.setPosition(joined.spawnX(), joined.spawnY(), joined.spawnZ());
        world.addEntity(player);
        /*
         * The one body this side runs ahead of the server. addEntity has already registered
         * it with the physics world, so this names that body rather than creating a second.
         */
        world.setPredictedPlayer(player);
        this.prediction = new ClientPrediction(player, world);
        this.mesher = new ChunkMeshBuilder(world.getChunkManager(), materials);

        this.camera = new Camera();
        camera.setSensitivity(settings.mouseSensitivity());
        /*
         * Coarse terrain is asked for rather than generated, and the request leaves the LOD
         * build worker, so it is wired here where the connection is.
         */
        this.renderer = new MasterRenderer(engine, camera, world, mesher, materials,
                (level, sx, sy, sz) -> connection.send(
                        new LodRequestSBPacket(level, sx, sy, sz)),
                renderDistance);
        this.packets = new ClientPacketHandler(
                world, renderer.lodManager(), prediction, chat, serverTick);

        /*
         * Registered here rather than inside the renderer because the view this stage reads
         * needs the world and the local player, and neither exists when the renderer is
         * built.
         */
        this.entityStage = new EntityRenderStage(
                new ClientEntityView(world, player, entityModels, settings.playerModel()),
                entityGeometry,
                camera::isAabbVisible,
                serverTick);
        this.renderer.pipeline().register(
                RenderPipeline.StagePhase.ENTITIES_OPAQUE, "Entities",
                (draws, partialTicks, deltaSeconds) ->
                        entityStage.submit(draws, partialTicks, deltaSeconds));

        this.renderer.setDebugRenderer(debugRenderer);
        this.renderer.pipeline().register(
                RenderPipeline.StagePhase.DEBUG, "DebugWireframes",
                (draws, partialTicks, deltaSeconds) -> debugRenderer.submit(draws));

        this.debug = new DebugOverlay(engine, camera, renderer, debugRenderer,
                world, mesher, world::chunksAccepted);
        this.debug.focusOn(player);

        LOG.info("Client constructed");
    }

    /**
     * The simulated one-way delay to run the loopback at, off unless asked for:
     * {@code -Dstrata.latency=120} for a flat delay, {@code -Dstrata.latency=120:30} to add
     * jitter. A loopback answers in the tick the question was asked, so prediction's
     * correction path never executes over one; this is how it is made to run without a
     * socket.
     */
    private static NetworkLatency configuredLatency() {
        String setting = System.getProperty("strata.latency");
        if (setting == null || setting.isBlank()) {
            return NetworkLatency.NONE;
        }
        try {
            int split = setting.indexOf(':');
            long base = Long.parseLong(
                    (split < 0 ? setting : setting.substring(0, split)).trim());
            long jitter = split < 0 ? 0 : Long.parseLong(setting.substring(split + 1).trim());
            NetworkLatency latency = new NetworkLatency(base, jitter);
            LOG.warn("Simulated latency {}ms (+{}ms jitter) each way",
                    base, jitter);
            return latency;
        } catch (IllegalArgumentException malformed) {
            LOG.error("strata.latency '{}' is not 'base' or "
                    + "'base:jitter'; running with none", setting);
            return NetworkLatency.NONE;
        }
    }

    /**
     * Opens a socket to a server running somewhere else. The only thing
     * {@code -Dstrata.connect=host:port} changes is which {@link Transport} the connection
     * is built on; login, prediction and streaming are the code that already ran over the
     * loopback.
     *
     * @param address {@code host:port}, or just a host for the default port.
     */
    private static Transport connectTo(String address) {
        int split = address.lastIndexOf(':');
        String host = split < 0 ? address.trim() : address.substring(0, split).trim();
        int port;
        try {
            port = split < 0 ? ServerConfig.DEFAULT_PORT
                    : Integer.parseInt(address.substring(split + 1).trim());
        } catch (NumberFormatException malformed) {
            throw new IllegalStateException(
                    "strata.connect '" + address
                            + "' is not 'host' or 'host:port'");
        }
        LOG.info("Connecting to {}:{}", host, port);
        try {
            return SocketTransport.connect(host, port, CONNECT_TIMEOUT_MS);
        } catch (IOException unreachable) {
            throw new IllegalStateException(
                    "Could not reach " + host + ":" + port
                            + " (" + unreachable.getMessage() + ")", unreachable);
        }
    }

    /**
     * Says hello and waits for the world. Blocking: there is nothing to draw until it
     * returns, so there is nothing else for the boot to do.
     *
     * <p>Singleplayer logs in exactly as a remote client would, over the same packets. Two
     * paths through login is how one of them rots.
     */
    private LoginSuccessCBPacket login() {
        connection.setState(ConnectionState.LOGIN);
        /*
         * Computed rather than read off the renderer, which does not exist until this
         * returns. A pure function of two client settings, so asking early and asking later
         * give the same answer.
         */
        int fullDetail = LodManager.lodStartChunks(renderDistance, LodManager.DEFAULT_LOD_START);
        connection.send(HelloSBPacket.of(fullDetail, renderDistance > fullDetail));

        LoginContext listener = new LoginContext();
        long deadline = System.nanoTime() + LOGIN_TIMEOUT_MS * 1_000_000L;
        while (listener.joined == null && System.nanoTime() < deadline) {
            if (!connection.isOpen()) {
                throw new IllegalStateException(
                        "The server closed during login"
                                + (listener.refused == null ? "" : ": " + listener.refused));
            }
            connection.tick(listener);
            if (listener.refused != null) {
                throw new IllegalStateException(
                        "Refused: " + listener.refused);
            }
            Thread.onSpinWait();
        }
        if (listener.joined == null) {
            throw new IllegalStateException(
                    "The server did not answer within "
                            + LOGIN_TIMEOUT_MS + "ms");
        }
        connection.setState(ConnectionState.PLAY);
        LOG.info("Joined '{}' at [{}, {}, {}]",
                listener.joined.worldName(), listener.joined.spawnX(),
                listener.joined.spawnY(), listener.joined.spawnZ());
        return listener.joined;
    }

    /**
     * Hears the two answers a hello can get, and nothing else. A play packet cannot reach
     * it: the connection is in {@code LOGIN}, and one arriving is refused on state well
     * before a handler is chosen.
     */
    private static final class LoginContext implements ClientContext {

        private LoginSuccessCBPacket joined;
        private String refused;

        @Override
        public void joined(LoginSuccessCBPacket packet) {
            this.joined = packet;
        }

        @Override
        public void refused(String reason) {
            this.refused = reason;
        }

        @Override public WorldSink world() {
            return null;
        }

        @Override public LodSink lod() {
            return null;
        }

        @Override public RemotePlayers players() {
            return null;
        }

        @Override public ChatSink chat() {
            return null;
        }

        @Override public void correctLocalPlayer(PlayerPositionCBPacket packet) {
        }
    }

    private static ResourceManager resolveResources() {
        return ResourceProvider.resourceManager();
    }

    /**
     * Activates the default shader pack, then registers and bakes every block's face
     * materials into the bindless material buffer before any chunk is meshed.
     */
    private void bakeMaterials() {
        engine.useShaderPack(ShaderPack.DEFAULT);
        BlockRegistry.resolveModels(new BlockModelLoader());
        /*
         * Per state, not per block: states of one block can resolve to different models and
         * therefore different materials, and registering only the default state's leaves
         * the others indexing a material the bindless table never received.
         */
        for (Block block : BlockRegistry.getAll()) {
            for (BlockState state : block.getStateDefinition().states()) {
                BlockMaterial material = state.getMaterial();
                if (material == null) continue;
                for (int face = 0; face < BlockMaterial.FACE_COUNT; face++) {
                    materials.register(material.face(face));
                }
            }
        }
        debugRenderer.initMaterials(materials, engine);
        materials.bake(engine);
    }

    // ===============================================================
    // Main Loop
    // ===============================================================

    /**
     * Runs until the window closes: advance the simulation clock, exchange packets on
     * each tick, and draw with interpolation between them.
     */
    public void run() {
        Thread.currentThread().setName("StrataMainThread");
        LOG.info("Entering main loop");

        engine.setVsync(framerateCap.isVsync());

        /*
         * The server already knows this radius — it was asked for in the hello — so nothing
         * here reaches across to tell it. The mirror is sized to the same volume: it
         * generates nothing, but it still decides what to release as the player moves, and
         * one that kept everything it was ever sent would grow without bound.
         */
        world.start(renderer.fullDetailChunks(), renderer.lodAlignedFullDetail());
        mesher.start();
        input.setCursorCaptured(true);

        engine.focusWindow();

        while (!engine.shouldClose()) {
            clock.advance();
            /*
             * Drained once per frame and before the ticks: both the client and the UI read
             * it, so draining in either leaves the other seeing nothing, and draining after
             * the ticks delays opening the box by a frame.
             */
            strokes = input.consumeKeyStrokes();
            typedText = input.consumeTypedText();

            while (clock.consumeTick()) {
                tick();
            }

            float partialTicks = clock.partialTicks();
            float deltaSeconds = clock.frameDeltaSeconds();

            drawFrame(partialTicks, deltaSeconds);
            engine.pollEvents();
            frameLimiter.limit(framerateCap.getFps());
        }

        shutdown();
    }

    /**
     * One client tick: take what has arrived, say what the player wants, and keep the
     * mirror's bookkeeping moving. Arrivals are applied first, so what is sent this tick
     * reacts to the newest state the server has published rather than one a tick older.
     */
    private void tick() {
        /*
         * Stepped here rather than per frame, so the clock advances on the simulation's
         * fixed schedule. Driven by the frame rate it would be a different clock on every
         * machine, which is the one thing it exists not to be.
         */
        serverTick.advance(ServerTick.SECONDS_PER_TICK);

        input.tick();

        if (Keybinds.CYCLE_FRAMERATE.isJustPressedTick()) {
            cycleFramerateCap();
        }
        if (!chat.isOpen() && Keybinds.HIDE_CURSOR.isJustPressedTick()) {
            input.setCursorCaptured(!input.isCursorCaptured());
        }

        connection.tick(packets);

        /*
         * Nothing is sampled while chat is open: the movement keys are letters then, and
         * an engine that walked forward because somebody typed 'w' would be unusable.
         */
        PlayerInputSBPacket intent = chat.isOpen()
                ? sampler.sampleIdle(player)
                : sampler.sample(player);
        connection.send(intent);
        /*
         * Applied locally too, so the world's step moves the player now rather than a round
         * trip from now. The server runs the same input through the same solver.
         */
        player.applyInput(intent.forward(), intent.strafe(), intent.vertical(),
                intent.flags(), intent.interactions());

        world.tick();
        /*
         * After the step, so what is stored against this input is the position it actually
         * produced — which is what the server's answer for this sequence is compared to.
         */
        prediction.record(intent);
        scheduleMeshing();
    }

    /**
     * Captures or releases the cursor to follow the chat box, rather than driving it.
     * Whether the box is open is the widget's decision, made from the same frame's input;
     * reading that state rather than the key is what keeps one stroke being acted on twice.
     */
    private void syncChatCursor() {
        if (chat.isOpen() == cursorReleasedForChat) {
            return;
        }
        cursorReleasedForChat = chat.isOpen();
        input.setCursorCaptured(!chat.isOpen());
    }

    /**
     * Switches between first and third person on {@code V}. Hardcoded rather than a
     * {@link Keybinds} entry because the stage and the camera have to agree about which
     * side of the camera you are on, and a binding that could be cleared would let them
     * disagree.
     *
     * <p>Read from the same drained strokes the UI reads and ignored while chat has them,
     * so typing a {@code v} does not spin the camera round.
     */
    private void pollViewToggle() {
        if (chat.isOpen()) {
            return;
        }
        for (KeyStroke stroke : strokes) {
            if (stroke.key() == GLFW.GLFW_KEY_V) {
                LOG.info("View is now {} person",
                        entityStage.toggleThirdPerson() ? "third" : "first");
                return;
            }
        }
    }

    private void sendChat(String line) {
        connection.send(new ChatSBPacket(line));
    }

    /**
     * Hands the chunks the mirror has marked stale to the mesher, nearest first. Skipped
     * while streaming is paused, so the debug cull freeze holds a genuinely fixed snapshot
     * rather than one that keeps filling in.
     */
    private void scheduleMeshing() {
        if (world.isStreamingPaused()) {
            return;
        }
        Vec3d pos = player.getPosition();
        mesher.setCenter(chunkOf(pos.getX()), chunkOf(pos.getY()), chunkOf(pos.getZ()));

        ChunkPos stale;
        while ((stale = world.getChunkManager().pollRemesh()) != null) {
            mesher.requestMesh(stale);
        }
    }

    private static int chunkOf(double worldCoordinate) {
        return Math.floorDiv((int) Math.floor(worldCoordinate), Chunk.SIZE);
    }

    private void drawFrame(float partialTicks, float deltaSeconds) {
        input.update();
        debug.beginFrame(deltaSeconds);

        /* Typing must not turn the player: the cursor is the box's while it is open. */
        camera.setLookEnabled(!chat.isOpen());
        pollViewToggle();
        camera.update(player, engine.renderSurface(), partialTicks,
                entityStage.isThirdPerson(), entityStage.cameraAttachment());

        RenderSurface surface = engine.renderSurface();
        /*
         * The UI works in logical units, so the scale applies to what it is told as well as
         * to what it draws: a mouse position left in physical pixels is the one unscaled
         * value in the system, and the one every hit test uses.
         */
        int scale = GuiScale.resolve(settings.guiScale(),
                surface.framebufferWidth(), surface.framebufferHeight());
        uiManager.render(new UiInput(
                surface.framebufferWidth() / scale, surface.framebufferHeight() / scale,
                (float) surface.getMouseX() / scale, (float) surface.getMouseY() / scale,
                scale, input.isMouseDown(), input.consumeMousePressed(),
                typedText, strokes, input.clipboard()));
        syncChatCursor();

        renderer.beginFrame();
        renderer.render(partialTicks, deltaSeconds);
    }

    // ===============================================================
    // Shutdown
    // ===============================================================

    /**
     * Shuts down in the order things depend on each other: the GPU is idled before
     * anything it might still be reading is released, the mesher stops before the
     * chunks it reads are cleared, and the server is stopped last because it is what
     * saves the world.
     */
    private void shutdown() {
        LOG.info("Shutting down client");
        engine.waitIdle();

        debugRenderer.dispose();
        entityGeometry.dispose();
        uiManager.dispose();
        renderer.cleanup();

        mesher.stop();
        /*
         * A session that corrected often was disagreeing with the server often, and this
         * line is the only evidence of it once the window is shut.
         */
        LOG.info("Prediction: {} correction(s), {} input(s) "
                        + "replayed, {} still unacknowledged{}",
                prediction.corrections(), prediction.replayedSteps(),
                prediction.unacknowledgedCount(),
                prediction.hasFailed() ? ", link declared failed" : "");
        connection.close();
        world.shutdown();
        if (server != null) {
            server.stop();
        }

        engine.shutdown();
        LOG.info("Client shutdown complete");
    }

    // ===============================================================
    // Access
    // ===============================================================

    public static StrataClient getInstance() {
        return instance;
    }

    public HeliosRenderEngine getRenderEngine() {
        return engine;
    }

    public RenderSurface getRenderSurface() {
        return engine.renderSurface();
    }

    public EngineClock getEngineClock() {
        return clock;
    }

    /** The world this client draws, which mirrors the server's. */
    public ClientWorld getWorld() {
        return world;
    }

    /** The local player, predicted here and confirmed by the server. */
    public ClientPlayerEntity getPlayer() {
        return player;
    }

    public Camera getCamera() {
        return camera;
    }

    public MasterRenderer getMasterRenderer() {
        return renderer;
    }

    public DebugRenderer getDebugRenderer() {
        return debugRenderer;
    }

    public UiManager getUiManager() {
        return uiManager;
    }

    public FramerateCap getFramerateCap() {
        return framerateCap;
    }

    /**
     * Sets the framerate cap, updating the CPU limiter and switching the present mode when
     * the V-Sync state changes, which rebuilds the swapchain. Main loop thread only;
     * {@code null} and the current value are ignored.
     */
    public void setFramerateCap(FramerateCap cap) {
        if (cap == null || cap == framerateCap) {
            return;
        }
        boolean vsyncChanged = cap.isVsync() != framerateCap.isVsync();
        this.framerateCap = cap;
        frameLimiter.reset();
        if (vsyncChanged) {
            engine.setVsync(cap.isVsync());
        }
        LOG.info("Framerate {}", cap.getDisplayName());
    }

    /** Advances to the next framerate cap in order, wrapping around. */
    public void cycleFramerateCap() {
        setFramerateCap(framerateCap.next());
        /* A setting changed while playing should still be set next time. */
        settings.setFramerateCap(framerateCap);
    }

    /**
     * Sets the active game UI panel, or clears it with {@code null}. Chat draws over it,
     * and it stops receiving input while the chat box is open.
     */
    public void setPanel(Panel panel) {
        this.gamePanel = panel;
    }

    /** The current game panel, or {@code null}. */
    public Panel getPanel() {
        return gamePanel;
    }
}
