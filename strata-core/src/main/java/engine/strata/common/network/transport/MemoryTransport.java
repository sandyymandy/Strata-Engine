package engine.strata.common.network.transport;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

// ===============================================================
// MemoryTransport
// ===============================================================

/**
 * A transport that never leaves the process: two linked halves, where what one sends
 * the other receives.
 *
 * <p>This is what singleplayer runs on. The client and the integrated server hold
 * ordinary connections and speak the ordinary protocol; the only thing missing is the
 * socket. Anything that works here and breaks over a network was relying on something
 * a network does not provide, which is the entire point of running singleplayer this
 * way rather than letting it reach into the server's world directly.
 *
 * <p>{@link #send} hands the frame to the <em>receiving</em> side's {@link NetworkThread},
 * which decodes it there. Delivering on the caller's thread would bill the receiver's
 * decode to the sender — the server's tick paying to decode chunks the client will read —
 * and would let code that depends on immediate delivery work here and break on a socket.
 *
 * <p>It copies each frame. Sharing the array would make this the one transport where two
 * sides share mutable state, so the first reused buffer would work in singleplayer and
 * corrupt itself over a socket.
 *
 * <p>A pair exists before either connection does, so frames can arrive before this end
 * has a handler. The handler is installed <em>through the same thread</em> that
 * dispatches, so an early frame is held and one arriving mid-drain is simply behind it in
 * the one queue there is — the ordering guarantee is unavailable to break rather than
 * maintained.
 *
 * <p>{@link #pair()} has no delay. {@link #pair(NetworkLatency)} holds each frame on a
 * shared scheduler before the same handoff, so what changes is when a frame reaches the
 * pump, not what happens once it does. Jitter can reorder two frames sent back to back,
 * which is deliberate — it is what a sequence number exists for.
 */
public final class MemoryTransport implements Transport {

    private static final Logger LOG = CoreLogger.get(MemoryTransport.class);

    /** Shared: the scheduled task only hands the frame on, so there is no state to race. */
    private static final ScheduledExecutorService LATENCY = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "StrataNet-latency");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * The two ends of one loopback link.
     *
     * @param client the end a client's connection is built on.
     * @param server the end the integrated server's connection is built on.
     */
    public record Pair(MemoryTransport client, MemoryTransport server) {

        /**
         * Waits until every frame sent so far has reached the far end's handler, both
         * ways. Only covers what already reached a pump: a send held by a non-zero
         * {@link NetworkLatency} has nothing queued yet to post a barrier behind.
         */
        public boolean settle(long timeoutMs) {
            boolean atClient = client.pump.flush(timeoutMs);
            boolean atServer = server.pump.flush(timeoutMs);
            return atClient && atServer;
        }
    }

    private final String name;

    /** This end's networking thread: it dispatches what arrives <em>here</em>. */
    private final NetworkThread pump;

    private MemoryTransport peer;

    /** Read and written only on {@link #pump}, which is why it needs no synchronisation. */
    private FrameHandler handler;

    /**
     * Frames that arrived before this end had a handler. A socket holds bytes written
     * before the far end reads; failing would crash at boot and dropping would desync.
     * Touched only on {@link #pump}, so a plain deque.
     */
    private final Deque<byte[]> beforeListening = new ArrayDeque<>();

    private volatile boolean open = true;

    /** This end's outbound delay. {@link NetworkLatency#NONE} unless asked for one. */
    private final NetworkLatency latency;

    private MemoryTransport(String name, NetworkLatency latency) {
        this.name = name;
        this.latency = latency;
        this.pump = new NetworkThread("StrataNet-" + name.replace("memory:", ""));
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /** A linked pair with no simulated delay, each end's pump already running. */
    public static Pair pair() {
        return pair(NetworkLatency.NONE);
    }

    /** A linked pair where every send is held for a sampled delay before reaching the peer. */
    public static Pair pair(NetworkLatency latency) {
        if (latency == null) {
            throw new IllegalArgumentException(
                    "a pair needs a latency, even if it is NONE");
        }
        MemoryTransport client = new MemoryTransport("memory:client", latency);
        MemoryTransport server = new MemoryTransport("memory:server", latency);
        client.peer = server;
        server.peer = client;
        client.pump.start();
        server.pump.start();
        LOG.debug("Loopback pair created ({})", latency);
        return new Pair(client, server);
    }

    // ===============================================================
    // Transport
    // ===============================================================

    /**
     * Posted rather than assigned, so installing a handler is ordered against frames
     * already in flight instead of racing them.
     */
    @Override
    public void onFrame(FrameHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException(
                    name + " needs a frame handler");
        }
        pump.post(() -> {
            this.handler = handler;
            while (!beforeListening.isEmpty()) {
                dispatch(beforeListening.pollFirst());
            }
        });
    }

    @Override
    public void send(byte[] frame) {
        if (frame == null || frame.length == 0) {
            throw new IllegalArgumentException(
                    name + " cannot send an empty frame");
        }
        if (!open) {
            /*
             * Writing to a closed link is not an error worth throwing over: a peer
             * disconnecting is ordinary, and it can happen between a caller's check
             * and its send. The frame is dropped, exactly as a socket would.
             */
            return;
        }
        byte[] copy = frame.clone();
        if (latency.isNone()) {
            peer.receive(copy);
        } else {
            LATENCY.schedule(() -> peer.receive(copy), latency.sample(), TimeUnit.MILLISECONDS);
        }
    }

    /**
     * Takes a frame from the peer, on the peer's thread, and queues it for this end's
     * own thread to deal with. The only work done on the sender's thread is the copy.
     */
    private void receive(byte[] frame) {
        pump.post(() -> {
            if (handler == null) {
                beforeListening.addLast(frame);
                return;
            }
            dispatch(frame);
        });
    }

    /**
     * Hands one frame to the handler, always on {@link #pump}. A handler that throws ends
     * the link: decoding is where a hostile frame is found, and carrying on would keep
     * feeding a peer that has proven it cannot be understood.
     */
    private void dispatch(byte[] frame) {
        try {
            handler.onFrame(frame);
        } catch (RuntimeException e) {
            LOG.error("{} could not handle a frame; closing",
                    name, e);
            close();
        }
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    /**
     * Closes both ends. Mutual because a peer going away is observable over a socket, and
     * code written against a link where only one end noticed would not survive meeting one.
     */
    @Override
    public void close() {
        if (!open) {
            return;
        }
        open = false;
        LOG.debug("{}", name);
        peer.close();
        pump.stop();
    }

    @Override
    public String peerName() {
        return peer.name;
    }

    /**
     * Always zero: a loopback hands a frame to the peer's network thread as it is sent
     * and has no bounded outbound queue to back up. There is nothing here for a sender to
     * throttle against, which is exactly why the overrun this exists to prevent was
     * invisible in singleplayer.
     */
    @Override
    public int outboundDepth() {
        return 0;
    }
}
