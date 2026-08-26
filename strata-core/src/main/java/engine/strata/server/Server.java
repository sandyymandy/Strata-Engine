package engine.strata.server;

import engine.helios.physics.core.PhysicsConfig;
import engine.strata.api.environment.ServerType;
import engine.strata.api.instance.InstancePaths;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.util.BlockPos;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.ServerTick;
import engine.strata.common.util.Vec3d;
import engine.strata.common.world.ServerWorld;
import engine.strata.common.world.chunk.ChunkPos;
import engine.strata.common.world.storage.WorldData;
import engine.strata.common.world.storage.WorldStorage;
import engine.strata.server.command.CommandRegistry;
import engine.strata.server.command.builtin.ServerCommands;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What every server is, hosted inside a client or running as a process of its own: an
 * authoritative world, a thread advancing it at a fixed rate, and players connected over
 * something.
 *
 * <p>The two kinds differ only in how players arrive — one loopback, or a listener
 * accepting many — and that is the whole of {@link #acceptConnections}. Everything else
 * lives here so a subclass cannot carry a copy that drifts, and any further difference
 * that turns out to be real belongs in {@link ServerType} as a property rather than a
 * branch.
 *
 * <p>The loop runs on this server's own thread at {@link PhysicsConfig#TICKS_PER_SECOND},
 * and nothing outside reaches into the world it owns: a client holds a connection, and
 * what crosses a connection is packets — as true of the integrated server as a dedicated
 * one.
 */
public abstract class Server {

    private static final Logger LOG = CoreLogger.get(Server.class);

    private static final long TICK_NANOS = (long) (1_000_000_000L / PhysicsConfig.TICKS_PER_SECOND);

    /**
     * How many ticks may be run back-to-back to repay a stall before the rest of the
     * debt is dropped. Without a bound, one long pause becomes a burst of simulation
     * that stalls the server again.
     */
    private static final int MAX_CATCH_UP_TICKS = 10;

    private static final double DEFAULT_SPAWN_X = 0.0;
    private static final double DEFAULT_SPAWN_Y = 90.0;
    private static final double DEFAULT_SPAWN_Z = 0.0;

    /** How often the sent-chunk sets are swept for chunks that have left the world. */
    private static final int SWEEP_INTERVAL_TICKS = (int) PhysicsConfig.TICKS_PER_SECOND;

    /** Ticks the cost window holds: five seconds, so one slow tick cannot own the mean. */
    private static final int TICK_WINDOW = (int) PhysicsConfig.TICKS_PER_SECOND * 5;

    /**
     * Seconds between "can't keep up" warnings while it stays true. A server over budget is
     * over budget every tick, and a warning per tick buries what it is warning about.
     */
    private static final int OVER_BUDGET_REPORT_SECONDS = 10;

    private final ServerType type;
    private final ServerWorld world;
    private final WorldStorage storage;

    /**
     * Everyone connected, joined or still logging in — a list even where only one kind of
     * server fills it, since a single-player shape is one a dedicated server would have to
     * replace rather than extend. Touched only on the server thread.
     */
    private final List<PlayerSession> sessions = new ArrayList<>();

    /** Sections the coarse-terrain worker produces, shared by every session. */
    private final LodSectionService lodSections;

    private final AtomicBoolean running = new AtomicBoolean(false);

    /**
     * How many ticks this server has run — the clock everything timed is stamped against.
     * Monotonic and never reset, so "this began at tick N" stays true for as long as the
     * server is up, and volatile because it is written on the tick thread and read wherever
     * a packet is built.
     *
     * <p>Deliberately not a wall-clock time: two sides agreeing on a count of ticks they
     * both step at a fixed rate is far easier to arrange than two sides agreeing on a time,
     * and animation only asks the first question.
     */
    private volatile long currentTick;

    /**
     * Set by whoever asks the server to stop, acted on by whoever owns the process.
     * Separate from {@link #stop()}, which joins the tick thread before saving — and a
     * {@code stop} command can arrive <em>on</em> that thread. Asking is safe from
     * anywhere; stopping is not.
     */
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private Thread thread;

    private final TickMonitor tickMonitor = new TickMonitor(TICK_NANOS, TICK_WINDOW);

    /**
     * One tree per server rather than a static one: a player argument resolves against a
     * particular world, and the tests stand up several servers at once.
     */
    private final CommandRegistry commands = ServerCommands.create();

    private boolean worldStarted;
    private int ticksSinceSweep;
    private int ticksSinceOverBudgetReport;

    /** The largest view distance any joined player asked for; see {@link #onPlayerJoined}. */
    private int widestView;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Opens a world and prepares a server around it. Nothing ticks until {@link #start}.
     * The seed is used only if no world exists at that name yet.
     */
    protected Server(ServerType type, String worldName, long seed) {
        this.type = type;

        Path worldDirectory = InstancePaths.saves().resolve(worldName);
        this.storage = WorldStorage.open(worldDirectory,
                WorldData.create(worldName, seed,
                        DEFAULT_SPAWN_X, DEFAULT_SPAWN_Y, DEFAULT_SPAWN_Z));

        /*
         * From storage, not the caller: a returning world reports the seed it was made
         * with, and generating around saved chunks with another surrounds every edit with
         * terrain that no longer matches.
         */
        this.world = new ServerWorld(worldName, storage.worldData().seed(), storage);
        this.lodSections = new LodSectionService(world.getChunkGenerator());

        /*
         * Hooked to the world rather than a packet handler: block behaviour changes blocks
         * too, and a change no player made is what a mirror cannot infer.
         */
        world.setBlockChangeListener(this::broadcastBlockUpdate);

        /* Air travels too, or a mirror cannot tell empty sky from sky yet to arrive. */
        world.getChunkManager().trackEmptyChunks();

        LOG.info("World '{}' opened at {}", worldName, worldDirectory);
    }

    /**
     * Tells everyone connected what somebody said, and puts it in the log. The console is
     * an audience rather than an observer: an operator watching a server needs to see what
     * is being said on it, and has no other window on to it.
     */
    public void broadcastChat(String sender, String text) {
        LOG.info("<{}> {}", sender, text);
        for (PlayerSession session : sessions) {
            session.sendChat(sender, text);
        }
    }

    /** The commands this server answers, shared by its console and its players. */
    public CommandRegistry commands() {
        return commands;
    }

    /** Tells everyone connected about a block that changed. */
    private void broadcastBlockUpdate(BlockPos pos, int stateId) {
        for (PlayerSession session : sessions) {
            session.sendBlockUpdate(pos, stateId);
        }
    }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Starts the tick thread. Takes no view distance — that is a client's request and
     * arrives with its hello, and a server with nobody connected has nothing to stream.
     */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        onStarted();

        thread = new Thread(this::run, threadName());
        thread.setDaemon(true);
        thread.start();
        LOG.info("Ticking at {} Hz on its own thread",
                (int) PhysicsConfig.TICKS_PER_SECOND);
    }

    /**
     * The tick loop: a fixed timestep with a bounded catch-up, so a stall is repaid
     * rather than either frozen through or silently ignored.
     */
    private void run() {
        long previous = System.nanoTime();
        long accumulated = 0;

        while (running.get()) {
            long now = System.nanoTime();
            accumulated += now - previous;
            previous = now;

            int ticks = 0;
            while (accumulated >= TICK_NANOS && ticks < MAX_CATCH_UP_TICKS) {
                accumulated -= TICK_NANOS;
                ticks++;
                long started = System.nanoTime();
                try {
                    tickOnce();
                } catch (RuntimeException e) {
                    LOG.error("Tick failed", e);
                }
                tickMonitor.record(System.nanoTime() - started);
            }
            if (accumulated > TICK_NANOS * MAX_CATCH_UP_TICKS) {
                /*
                 * Mechanism rather than diagnosis: repaying the debt in full would stall
                 * the server again. What it cost is the monitor's to report.
                 */
                LOG.debug("Dropping {} tick(s) of debt", accumulated / TICK_NANOS);
                accumulated = 0;
            }
            reportIfOverBudget();

            long sleep = (TICK_NANOS - accumulated) / 1_000_000L;
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Publishing before simulating would answer the previous tick's question. */
    private void tickOnce() {
        currentTick++;
        acceptConnections();
        receive();
        world.tick();
        offerNewChunks();
        publish();
        sweep();
    }

    /**
     * Hands every chunk that became available this tick to every session.
     *
     * <p><b>Drained here rather than inside a session.</b> These are one queue per world,
     * so a session polling them takes each entry for itself and every other session never
     * learns the chunk existed. Read once, offered to all, and each session decides whether
     * it is in its player's range and still unsent.
     */
    private void offerNewChunks() {
        ChunkPos pos;
        while ((pos = world.getChunkManager().pollRemesh()) != null) {
            long key = pos.packed();
            for (PlayerSession session : sessions) {
                session.offerChunk(key);
            }
        }
        while ((pos = world.getChunkManager().pollEmptyChunk()) != null) {
            long key = pos.packed();
            for (PlayerSession session : sessions) {
                session.offerEmptyChunk(key);
            }
        }
    }

    /**
     * Takes on any connections that have arrived — the one thing the two kinds of server
     * genuinely differ about.
     */
    protected abstract void acceptConnections();

    /**
     * Takes a new connection into the fold, in {@code LOGIN}, with no player behind it yet
     * and already listening.
     */
    protected final PlayerSession accept(Transport transport) {
        PlayerSession session = new PlayerSession(this, world, transport, lodSections);
        sessions.add(session);
        return session;
    }

    /**
     * Everyone connected, for a session working out who its player can see. Read rather
     * than drained, which is what makes it safe to hand round. Touched only on the server
     * thread.
     */
    List<PlayerSession> sessions() {
        return sessions;
    }

    private void receive() {
        for (PlayerSession session : sessions) {
            session.receive();
        }
    }

    private void publish() {
        for (PlayerSession session : sessions) {
            session.publish();
        }
        sessions.removeIf(session -> {
            if (session.isOpen()) {
                return false;
            }
            /*
             * The body goes with the session, or a departed player stays in the world
             * forever — still ticked, still stepped, still counted as online.
             */
            world.removePlayer(session.player());
            /*
             * And its pending coarse sections, or the service keeps a result queue for a
             * player who is gone, held for the life of the server.
             */
            lodSections.forget(session);
            LOG.info("A session closed ({}); {} remaining",
                    session.streamSummary(), sessions.size() - 1);
            return true;
        });
    }

    /**
     * Says so, occasionally, while the average tick no longer fits its budget. Fires on
     * measured cost rather than accumulated debt: debt says the server fell behind at some
     * point, cost says whether it can keep up at all. The worst tick in the window goes
     * with it, so an occasional stall reads differently from a sustained load.
     */
    private void reportIfOverBudget() {
        if (++ticksSinceOverBudgetReport
                < OVER_BUDGET_REPORT_SECONDS * PhysicsConfig.TICKS_PER_SECOND) {
            return;
        }
        ticksSinceOverBudgetReport = 0;
        if (!tickMonitor.isOverBudget()) {
            return;
        }
        LOG.warn("Can't keep up: {} ms per tick against a {} ms budget, worst {} ms",
                String.format("%.1f", tickMonitor.meanMillis()),
                String.format("%.1f", tickMonitor.budgetMillis()),
                String.format("%.1f", tickMonitor.worstMillis()));
    }

    /** Housekeeping that is O(what has been sent) and urgent for nobody. */
    private void sweep() {
        if (++ticksSinceSweep < SWEEP_INTERVAL_TICKS) {
            return;
        }
        ticksSinceSweep = 0;
        for (PlayerSession session : sessions) {
            session.forgetUnloadedChunks();
        }
    }

    /**
     * Called when a session finishes logging in, with the full-detail radius that client
     * asked for and whether its volume must tile against coarser rings.
     *
     * <p>Streaming starts here rather than in {@link #start} because how much terrain to
     * keep loaded is a client's request, and a server with nobody connected has no radius
     * to stream at.
     */
    void onPlayerJoined(PlayerSession session, int viewDistanceChunks, boolean lodAligned) {
        if (!worldStarted) {
            world.start(viewDistanceChunks, lodAligned);
            lodSections.start();
            worldStarted = true;
            widestView = viewDistanceChunks;
        } else if (viewDistanceChunks > widestView) {
            /*
             * The maximum over everyone joined, since the world must keep loaded what the
             * farthest-seeing player needs. It never narrows again when they leave: that
             * unloads terrain another player may walk straight back into, to reclaim memory
             * nobody is short of.
             */
            widestView = viewDistanceChunks;
            world.start(viewDistanceChunks, lodAligned);
            LOG.info("Widened the loaded radius to {} chunks for a farther-seeing player",
                    viewDistanceChunks);
        }
        /*
         * Both are needed, not one: preloadChunks only asks for chunks that do not exist
         * yet, so a world somebody else already generated produces nothing from it.
         */
        session.sendExistingWorld();

        Vec3d spawn = session.player().getPosition();
        world.preloadChunks(spawn.getX(), spawn.getY(), spawn.getZ());
    }

    /** Called once the world is open and before the tick thread starts. */
    protected void onStarted() {
    }

    /** Called after the tick thread has stopped and before the world is saved. */
    protected void onStopping() {
    }

    /**
     * Stops ticking, saves, and closes the world. The thread is joined before anything is
     * saved: a chunk captured mid-tick reaches disk half-finished.
     */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        LOG.info("Stopping");
        if (thread != null) {
            try {
                thread.join(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        onStopping();
        lodSections.stop();
        for (PlayerSession session : sessions) {
            LOG.info("Session: {}; {}", session.streamSummary(), session.inputSummary());
            session.close();
        }
        sessions.clear();
        world.save();
        world.shutdown();
        LOG.info("Stopped");
    }

    protected String threadName() {
        return "StrataServer";
    }

    // ===============================================================
    // Access
    // ===============================================================

    public ServerType type() {
        return type;
    }

    /**
     * How many ticks this server has run — the value clients estimate, and what everything
     * timed is stamped against. See {@link ServerTick}.
     */
    public long currentTick() {
        return currentTick;
    }

    /** The authoritative world, ticked on this server's thread. */
    public ServerWorld world() {
        return world;
    }

    protected WorldStorage storage() {
        return storage;
    }

    public long seed() {
        return world.getSeed();
    }

    public boolean isRunning() {
        return running.get();
    }

    /** What ticks have been costing, for the warning and for {@code tps}. */
    public TickMonitor tickMonitor() {
        return tickMonitor;
    }

    /** Asks for a stop from any thread. See {@link #stopRequested}. */
    public void requestStop() {
        stopRequested.set(true);
    }

    public boolean isStopRequested() {
        return stopRequested.get();
    }
}
