package engine.strata.common.network;

import engine.strata.common.network.context.PacketContext;
import engine.strata.common.network.packet.Packet;
import engine.strata.common.network.packet.PacketCodec;
import engine.strata.common.network.packet.PacketFormatException;
import engine.strata.common.network.packet.PacketHandler;
import engine.strata.common.network.packet.PacketRegistry;
import engine.strata.common.network.packet.PacketSpec;
import engine.strata.common.network.packet.clientbound.LoginSuccessCBPacket;
import engine.strata.common.network.transport.Transport;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

// ===============================================================
// Connection
// ===============================================================

/**
 * One ordered channel to a peer: sends packets, and holds what arrives until the tick
 * asks for it.
 *
 * <h2>Arriving off-thread, applied on the tick</h2>
 *
 * <p>A transport delivers whenever it delivers. The simulation advances on the tick.
 * So frames are decoded as they arrive and the resulting packets are queued, and
 * nothing is handled until {@link #tick} drains that queue at one defined
 * point in the frame &mdash; the same discipline the client uses for the remesh
 * queue.
 *
 * <p>This matters most where it looks least necessary. Over a loopback transport
 * there is no socket to impose a boundary, so a handler called on the sender's
 * thread would be reaching straight into the receiver's world from another thread,
 * and singleplayer would work perfectly right up until a real socket appeared.
 *
 * @param <C> the side's context, which is what its packets are handled through.
 */
public final class Connection<C extends PacketContext> {

    private static final Logger LOG = CoreLogger.get(Connection.class);

    /**
     * How many undelivered packets may pile up before the connection is dropped.
     *
     * <p>Not a rate limit &mdash; that belongs with the server, against a real peer.
     * This is the bound that stops an unread queue from being an unbounded
     * allocation, which is a bug rather than a policy: a peer sending faster than the
     * tick can drain, for any reason including a stalled tick, must fail loudly
     * instead of consuming the heap.
     */
    private static final int MAX_PENDING = 4096;

    private final Transport transport;
    private final PacketFlow receiving;

    /** Read on the transport thread, written on the tick thread. */
    private volatile ConnectionState state = ConnectionState.HANDSHAKE;

    private final Queue<Packet<?>> inbound = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pending = new AtomicInteger();

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Opens a connection over a transport.
     *
     * @param transport the link to the peer.
     * @param receiving the direction this side accepts. A server receives
     *                  {@link PacketFlow#SERVER_BOUND} and sends the opposite.
     */
    public Connection(Transport transport, PacketFlow receiving) {
        if (transport == null || receiving == null) {
            throw new IllegalArgumentException(
                    "A connection needs a transport and a direction");
        }
        this.transport = transport;
        this.receiving = receiving;
        PacketRegistry.ensureLoaded();
        transport.onFrame(this::acceptFrame);
    }

    // ===============================================================
    // Sending
    // ===============================================================

    /**
     * Sends a packet, if it may travel this way.
     *
     * @param packet the packet to send.
     */
    public void send(Packet<?> packet) {
        if (packet == null) {
            throw new IllegalArgumentException("Cannot send nothing");
        }
        PacketSpec<?, ?> type = packet.spec();
        if (type.flow() != receiving.opposite()) {
            throw new PacketFormatException(
                    "Cannot send " + type + ": it travels " + type.flow()
                            + " and this side sends " + receiving.opposite());
        }
        if (type.state() != state) {
            throw new PacketFormatException(
                    "Cannot send " + type + " while the connection is in " + state);
        }
        if (!transport.isOpen()) {
            return;
        }
        transport.send(PacketCodec.encode(packet));
    }

    // ===============================================================
    // Receiving
    // ===============================================================

    /**
     * Decodes an arriving frame and queues it. Runs on the transport's thread.
     *
     * <p>A frame that cannot be trusted ends the connection rather than being
     * skipped. Throwing here would only kill a transport thread nobody is watching,
     * so the failure is logged and the link closed, which is what the far end needs
     * to observe anyway.
     */
    private void acceptFrame(byte[] frame) {
        try {
            Packet<?> packet = PacketCodec.decode(frame, state, receiving);
            /*
             * The transition happens here, on the thread that decoded the packet that
             * causes it, rather than when a tick later notices it in the queue. The gate
             * above is evaluated per frame as it arrives, so anything the server sends
             * after login — and it sends the world immediately — would arrive while this
             * side was still nominally logging in, and be refused as a wrong-state packet
             * that drops the connection. The window is however long the receiver takes to
             * reach its next tick, which is forever in frame-time terms.
             */
            if (packet instanceof LoginSuccessCBPacket) {
                setState(ConnectionState.PLAY);
            }
            if (pending.get() >= MAX_PENDING) {
                LOG.error("Peer {} has {} packets undelivered; closing",
                        transport.peerName(), MAX_PENDING);
                transport.close();
                return;
            }
            inbound.add(packet);
            pending.incrementAndGet();
        } catch (PacketFormatException e) {
            LOG.error("Dropping connection to {}: {}",
                    transport.peerName(), e.getMessage());
            transport.close();
        }
    }

    /**
     * Hands every packet that has arrived to its handler, in the order it arrived.
     *
     * <p>Call once per tick, from the tick thread. A listener that throws stops this
     * drain: the remaining packets stay queued for the next tick rather than being
     * discarded, because a handler failing says nothing about the packets behind it.
     *
     * @param listener the receiving side.
     * @return how many packets were delivered.
     */
    @SuppressWarnings("unchecked")
    public int tick(C context) {
        if (context == null) {
            throw new IllegalArgumentException(
                    "Cannot deliver packets without a context");
        }
        int delivered = 0;
        Packet<?> packet;
        while ((packet = inbound.poll()) != null) {
            pending.decrementAndGet();
            /*
             * The cast is safe because of the direction check in the registry: a
             * connection only ever decodes packets whose flow matches the side it
             * receives on, and a flow fixes which context a packet is written against.
             * There is no way to enqueue a packet meant for the other side.
             */
            PacketHandler<Packet<?>, C> handler =
                    (PacketHandler<Packet<?>, C>) packet.spec().handler();
            handler.handle(packet, context);
            delivered++;
        }
        return delivered;
    }

    // ===============================================================
    // State & Teardown
    // ===============================================================

    /** @return the state this connection is in. */
    public ConnectionState state() {
        return state;
    }

    /**
     * Advances the connection to a new state. Call from the tick thread, once the
     * packet that completes the previous state has been handled.
     *
     * @param state the state to enter.
     */
    public void setState(ConnectionState state) {
        if (state == null) {
            throw new IllegalArgumentException(
                    "A connection is always in some state");
        }
        this.state = state;
        LOG.debug("Peer {} is now in {}", transport.peerName(), state);
    }

    /** @return how many frames are waiting to go out on this connection. */
    public int outboundDepth() {
        return transport.outboundDepth();
    }

    /** @return the direction this side accepts. */
    public PacketFlow receiving() {
        return receiving;
    }

    /** @return how many packets have arrived and not yet been delivered. */
    public int pending() {
        return pending.get();
    }

    /** @return {@code true} while packets can still travel. */
    public boolean isOpen() {
        return transport.isOpen();
    }

    /** @return the peer's opaque label, for logs. */
    public String peerName() {
        return transport.peerName();
    }

    /** Closes the link. Queued packets are dropped; the peer is gone either way. */
    public void close() {
        transport.close();
        inbound.clear();
        pending.set(0);
        LOG.info("Peer {} disconnected", transport.peerName());
    }
}
