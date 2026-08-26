package engine.strata.server;

import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.chunk.ChunkGenerator;
import engine.strata.common.world.chunk.SectionPos;
import org.apache.logging.log4j.Logger;

import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

// ===============================================================
// LodSectionService
// ===============================================================

/**
 * Answers requests for coarse sections, off the tick.
 *
 * <p>A section costs about what a chunk costs to generate &mdash; the same density
 * field, sampled at a wider stride &mdash; and a client filling its rings asks for
 * thousands of them. Generating one inside {@code receive()} would put that on the
 * tick, so requests are queued as they arrive and a worker of this service's own
 * turns them into results. {@link ChunkGenerator#generateLodSection} touches no
 * shared chunk state, which is what makes that safe rather than merely convenient.
 *
 * <p><strong>Nothing here sends anything.</strong> Results are collected and drained
 * by the server on its own thread, so every packet still leaves in tick order from
 * the one place that sends them. A worker writing to the connection would work today
 * and would be the first thing to go wrong when a second player exists.
 *
 * <p><strong>A result goes back to whoever asked for it.</strong> Requests carry their
 * session and finished sections land in that session's own queue, because a single shared
 * queue hands each result to whichever session polls first — which is invisible with one
 * player and serves the wrong terrain to both with two. Two players asking for the same
 * section still generate it twice; a shared cache is a separate change and would hide
 * whether this routing works.
 *
 * <p>An all-air section is a result like any other. The generator answers {@code null}
 * for one, and that answer is carried through as {@link Result#isEmpty()} rather than
 * being dropped &mdash; a section nobody mentions is one the client must assume is
 * still coming.
 */
final class LodSectionService {

    private static final Logger LOG = CoreLogger.get(LodSectionService.class);

    /** How long the worker waits for a request before checking whether it should stop. */
    private static final long POLL_TIMEOUT_MS = 100;

    private final ChunkGenerator generator;

    private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();

    /**
     * Finished sections per session. Entries appear on a session's first request and are
     * removed when it closes, so a departed player's queue cannot grow with answers to
     * questions nobody is left to hear.
     */
    private final Map<PlayerSession, Queue<Result>> results = new ConcurrentHashMap<>();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private Thread worker;

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    /**
     * @param generator the world's generator, which coarse sections come from.
     */
    LodSectionService(ChunkGenerator generator) {
        if (generator == null) {
            throw new IllegalArgumentException(
                    "Coarse sections need a generator to come from");
        }
        this.generator = generator;
    }

    /** Starts the generation worker. */
    void start() {
        if (running.compareAndSet(false, true)) {
            worker = new Thread(this::runWorker, "StrataServerLodGen");
            worker.setDaemon(true);
            worker.start();
            LOG.info("Coarse section worker started");
        }
    }

    /** Stops the worker and drops whatever was still queued. */
    void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (worker != null) {
            worker.interrupt();
        }
        requests.clear();
        results.clear();
        LOG.info("Coarse section worker stopped");
    }

    // ===============================================================
    // The Queues
    // ===============================================================

    /**
     * Queues a section to generate. Called on the server thread, from the packet
     * handler.
     *
     * @param level the detail level.
     * @param x     section X in that level's grid.
     * @param y     section Y in that level's grid.
     * @param z     section Z in that level's grid.
     */
    void request(PlayerSession requester, int level, int x, int y, int z) {
        if (running.get()) {
            results.computeIfAbsent(requester, session -> new ConcurrentLinkedQueue<>());
            requests.add(new Request(requester, SectionPos.pack(level, x, y, z)));
        }
    }

    /**
     * Takes the next section finished for one session, if there is one. Called on the
     * server thread.
     *
     * @param session whose answers to take.
     * @return a finished section, or {@code null} when none is waiting for it.
     */
    Result poll(PlayerSession session) {
        Queue<Result> queue = results.get(session);
        return queue == null ? null : queue.poll();
    }

    /** Drops a departed session's pending answers. Called on the server thread. */
    void forget(PlayerSession session) {
        results.remove(session);
    }

    // ===============================================================
    // The Worker
    // ===============================================================

    private void runWorker() {
        while (running.get()) {
            Request request;
            try {
                request = requests.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            if (request == null) {
                continue;
            }

            SectionPos pos = SectionPos.fromLong(request.packed());
            try {
                short[] voxels = generator.generateLodSection(
                        pos.level(), pos.x(), pos.y(), pos.z());
                /*
                 * Looked up rather than held: the session may have closed while this
                 * section generated, and forget() has then already removed the queue.
                 * Dropping the result is correct — nobody is waiting for it.
                 */
                Queue<Result> queue = results.get(request.requester());
                if (queue != null) {
                    queue.add(new Result(pos.level(), pos.x(), pos.y(), pos.z(), voxels));
                }
            } catch (RuntimeException e) {
                /*
                 * The section is not answered at all, which the client reads as one
                 * that has not arrived: it keeps the volume covered by something
                 * coarser rather than drawing a hole. Failing the whole connection
                 * over one section would be a worse answer than a slightly blunter
                 * horizon.
                 */
                LOG.error("Generating {} failed", pos, e);
            }
        }
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A section to generate, and who asked for it.
     *
     * @param requester the session the answer belongs to.
     * @param packed    the packed {@link SectionPos}.
     */
    private record Request(PlayerSession requester, long packed) {
    }

    /**
     * A generated section, ready to send.
     *
     * @param level  the detail level.
     * @param x      section X in that level's grid.
     * @param y      section Y in that level's grid.
     * @param z      section Z in that level's grid.
     * @param voxels the downsampled block ids, or {@code null} when the whole section
     *               is air.
     */
    record Result(int level, int x, int y, int z, short[] voxels) {

        /** @return {@code true} when the section holds nothing but air. */
        boolean isEmpty() {
            return voxels == null;
        }
    }
}
