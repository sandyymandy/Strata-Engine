package engine.strata.common.network.transport;

import engine.strata.common.network.Connection;
// ===============================================================
// Transport
// ===============================================================

/**
 * Moves encoded frames between two peers, and does nothing else.
 *
 * <p>Everything above this interface is written once. A loopback that hands frames
 * straight to the other side of the same process, a socket, and a relayed
 * peer-to-peer link are the same thing to a {@link Connection}; if code above here
 * can tell which it has, the seam has already failed.
 *
 * <h2>A peer is an identity, not an address</h2>
 *
 * <p>There is deliberately no host and no port anywhere in this interface, and
 * {@link #peerName()} is a label for logs rather than something to connect with. The
 * intended way friends host for each other is a relayed link where a peer <em>is</em>
 * an account id and no address exists on either side to expose. An interface that
 * could report an address would eventually be asked to, and a host's address that
 * reaches a log line has left the host.
 *
 * <h2>Threads</h2>
 *
 * <p>{@link #send} may be called from the tick thread. {@link FrameHandler#onFrame}
 * is called on whatever thread the transport receives on, which is why a connection
 * queues rather than acts.
 */
public interface Transport {

    /**
     * Called with each frame that arrives, on the transport's own thread.
     */
    @FunctionalInterface
    interface FrameHandler {

        /**
         * @param frame the frame received. The transport hands over ownership; the
         *              handler may keep it.
         */
        void onFrame(byte[] frame);
    }

    /**
     * Installs the handler frames are delivered to. Called once, before any frame is
     * expected.
     *
     * @param handler the receiver.
     */
    void onFrame(FrameHandler handler);

    /**
     * Sends a frame to the peer.
     *
     * @param frame the frame to send.
     */
    void send(byte[] frame);

    /** @return {@code true} while frames can still travel. */
    boolean isOpen();

    /**
     * Closes the link. Idempotent, because both a clean disconnect and a protocol
     * failure end here.
     */
    void close();

    /**
     * @return a short label for this peer, for logs. Opaque by design: it identifies
     *         a peer without describing how to reach one.
     */
    String peerName();

    /**
     * @return how many frames are waiting to go out.
     *
     *         <p>A transport drops a peer that stops reading rather than buffering without
     *         bound, so a sender that keeps queueing into a backlog eventually disconnects
     *         the very player it is serving. This is what lets a sender notice first and
     *         hold off, instead of budgets being tuned to sum to less than a limit they
     *         cannot see.
     */
    int outboundDepth();
}
