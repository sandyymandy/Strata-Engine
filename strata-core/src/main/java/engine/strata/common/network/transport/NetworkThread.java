package engine.strata.common.network.transport;

import engine.strata.common.network.Connection;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

// ===============================================================
// NetworkThread
// ===============================================================

/**
 * One side's networking thread: everything that arrives for that side is turned from
 * bytes into packets here, in the order it arrived.
 *
 * <h2>Why a thread at all</h2>
 *
 * <p>Frames have to be decoded somewhere, and until this existed that somewhere was
 * <em>whichever thread happened to call {@code send}</em> &mdash; a loopback delivers
 * on the caller's thread, so the server's tick paid to decode every chunk the client
 * would read, and the client's render thread paid for the far side of its own input.
 * Which game thread absorbed the codec was decided by who sent, which is both
 * arbitrary and invisible. Decoding is the receiver's cost, so it belongs on a thread
 * the receiver owns.
 *
 * <h2>One thread, many transports</h2>
 *
 * <p>A pump belongs to a <em>side</em>, not to a link. A dedicated server with fifty
 * players has fifty transports and one of these; a thread per connection would be a
 * hundred threads to do the work of one. The loopback has a pump at each end because
 * it has one connection at each end, which is the same rule and not a special case.
 *
 * <p>Work runs in the order it was posted, on one thread, and that is the whole
 * ordering guarantee everything above a transport is entitled to. Two threads posting
 * at once are ordered against each other by whoever got there first, exactly as two
 * threads writing to a socket are.
 *
 * <h2>What it does not do</h2>
 *
 * <p>It does not touch the world, and nothing it runs may. Its job ends when a decoded
 * packet is on a {@link Connection}'s inbound queue; the tick is what takes them off.
 * A pump that called a listener would have moved the problem rather than solved it.
 */
public final class NetworkThread {

    private static final Logger LOG = CoreLogger.get(NetworkThread.class);

    /** How long the loop waits for work before checking whether it should stop. */
    private static final long POLL_TIMEOUT_MS = 100;

    private final String name;
    private final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile Thread thread;

    // ===============================================================
    // Construction & Lifecycle
    // ===============================================================

    /**
     * @param name the thread's name, which is what a stack trace will call it.
     */
    public NetworkThread(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException(
                    "A network thread needs a name");
        }
        this.name = name;
    }

    /** Starts the loop. Idempotent. */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread started = new Thread(this::run, name);
        started.setDaemon(true);
        this.thread = started;
        started.start();
        LOG.debug("{} started", name);
    }

    /**
     * Stops the loop and drops whatever is still queued.
     *
     * <p>Dropping rather than draining, because this is reached when a link has closed
     * and the frames still in hand are for a peer that has gone. Draining them would
     * mean decoding packets on behalf of a connection that will never deliver them.
     * How many were dropped is logged, since a large number there means something
     * closed while it was still busy.
     */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        int dropped = queue.size();
        queue.clear();

        Thread active = thread;
        if (active != null && active != Thread.currentThread()) {
            active.interrupt();
            try {
                active.join(1_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        LOG.debug("{} stopped, {} frame(s) dropped", name, dropped);
    }

    // ===============================================================
    // Posting Work
    // ===============================================================

    /**
     * Queues work to run on this thread, after everything already queued.
     *
     * <p>Silently ignored once stopped. A frame arriving for a closed link is
     * ordinary &mdash; a peer can go away between a caller's check and its send, and a
     * socket drops what it cannot deliver rather than complaining.
     *
     * @param work what to run.
     */
    public void post(Runnable work) {
        if (work == null) {
            throw new IllegalArgumentException(
                    "Cannot post nothing to " + name);
        }
        if (running.get()) {
            queue.add(work);
        }
    }

    /**
     * Waits until everything posted before this call has run.
     *
     * <p>A barrier rather than a poll: the latch is queued like any other work, so it
     * runs when its turn comes and cannot report an empty queue that is about to fill
     * again. Note what it does <em>not</em> promise &mdash; work posted by the work it
     * waited for is behind it, so a handler that answers on hearing a frame has not
     * necessarily been answered by the time this returns.
     *
     * @param timeoutMs how long to wait before giving up.
     * @return {@code true} if the barrier ran, {@code false} on timeout or if the
     *         thread is not running.
     */
    public boolean flush(long timeoutMs) {
        if (!running.get() || Thread.currentThread() == thread) {
            return false;
        }
        CountDownLatch reached = new CountDownLatch(1);
        post(reached::countDown);
        try {
            return reached.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** @return {@code true} when called from this thread. */
    public boolean isCurrent() {
        return Thread.currentThread() == thread;
    }

    /** @return {@code true} while the loop is running. */
    public boolean isRunning() {
        return running.get();
    }

    // ===============================================================
    // The Loop
    // ===============================================================

    private void run() {
        while (running.get()) {
            Runnable work;
            try {
                work = queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            if (work == null) {
                continue;
            }
            try {
                work.run();
            } catch (RuntimeException e) {
                /*
                 * Nobody is watching this thread, so a failure that ended it would
                 * look like a game that quietly stopped receiving. It is logged and
                 * the loop continues; deciding that a link is finished belongs to
                 * whoever posted the work, which can see what the frame was for.
                 */
                LOG.error("{} failed handling a frame", name, e);
            }
        }
    }
}
