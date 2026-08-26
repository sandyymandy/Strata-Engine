package engine.strata.common.network.transport;

import engine.strata.api.data.VarInts;
import engine.strata.common.network.packet.PacketCodec;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

// ===============================================================
// SocketTransport
// ===============================================================

/**
 * A transport over a TCP socket: the same link {@link MemoryTransport} provides, between
 * two processes instead of two objects.
 *
 * <p>The second implementation of an interface that had one, which is what makes the
 * interface worth anything. Singleplayer keeps the loopback: two objects in one process
 * have no business serialising through the kernel.
 *
 * <p>Framing is a varint length then that many bytes. Three consequences, all of which
 * work in testing and fail on a real link if skipped:
 *
 * <ul>
 *   <li><b>A read is not a frame.</b> Blocking on a {@link DataInputStream} makes
 *       reassembly the stream's problem rather than ours.</li>
 *   <li><b>A declared length is not trusted.</b> It is an allocation request from a
 *       possibly hostile peer, checked against {@link PacketCodec#MAX_FRAME_BYTES}
 *       before a byte is reserved.</li>
 *   <li><b>Ending mid-frame is not the same as ending.</b> A stop at a frame boundary
 *       is an ordinary disconnect; one halfway through a payload is a link that broke,
 *       and only the second is worth looking into.</li>
 * </ul>
 *
 * <p>Reading blocks and a {@link NetworkThread} is a work queue, so the socket brings a
 * reader thread of its own. It does not bring decoding: complete frames are posted to
 * the pump exactly as the loopback posts them. A thread per connection will not scale to
 * a populated server — a selector will — but swapping is contained here precisely
 * because {@link Transport} hides which is underneath.
 *
 * <p>Writing blocks too and {@link #send} runs on the tick thread, so frames go to a
 * queue a writer drains. {@link #peerName()} is a label rather than a host and port: an
 * interface that could report an address would eventually be asked to.
 */
public final class SocketTransport implements Transport {

    private static final Logger LOG = CoreLogger.get(SocketTransport.class);

    /**
     * Frames that may wait to be written before the link is given up on. A peer this far
     * behind is not draining at all, and both alternatives are worse: dropping loses a
     * chunk the receiver cannot know is missing, and blocking hands a stalled peer the
     * server's clock.
     */
    static final int OUTBOUND_CAPACITY = 512;

    /** How long the writer waits for work before checking whether it should stop. */
    private static final long POLL_TIMEOUT_MS = 100;

    /**
     * How long {@link #close()} lets the writer finish what is already queued.
     *
     * <p>Closing used to shut the socket out from under the writer, so anything still in
     * the queue was discarded. That is invisible for the frames it usually loses and not
     * invisible at all for the one it was most likely to: a disconnect reason is sent and
     * the link closed immediately after, so the side being refused could be left with a
     * dropped connection and no sentence explaining it.
     *
     * <p>Bounded, because a peer that has stopped reading must not be able to hold a
     * server thread here. Losing the tail to a peer that is not listening is what closing
     * a broken link means.
     */
    private static final long CLOSE_DRAIN_MS = 250;

    /**
     * Queued by {@link #close()} to end the writer once it has written everything ahead
     * of it.
     *
     * <p>A sentinel rather than a flag, because a flag is only read between frames and the
     * writer spends most of its life parked in {@code poll}: closing a quiet link would
     * then wait out the poll timeout for nothing. Queued, it arrives immediately when the
     * link is quiet and takes its turn behind the backlog when it is not. Compared by
     * identity, so it cannot collide with a real frame.
     */
    private static final byte[] CLOSE_SENTINEL = new byte[0];

    private final String name;
    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;

    /** This end's decode pump. Frames are posted here; nothing decodes on the reader. */
    private final NetworkThread pump;

    private final LinkedBlockingQueue<byte[]> outbound =
            new LinkedBlockingQueue<>(OUTBOUND_CAPACITY);

    private volatile boolean open = true;

    /** Set once by {@link #onFrame}, before the reader that reads it is started. */
    private FrameHandler handler;

    private Thread reader;
    private final Thread writer;

    private SocketTransport(String name, Socket socket) throws IOException {
        this.name = name;
        this.socket = socket;
        /*
         * Nagle batches small writes to save headers, which is the wrong trade for an
         * input packet: it would hold a keypress back waiting for company.
         */
        socket.setTcpNoDelay(true);
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));

        this.pump = new NetworkThread("StrataNet-" + name.replace("socket:", ""));
        this.pump.start();

        this.writer = new Thread(this::writeLoop, "StrataNetWrite-" + name.replace("socket:", ""));
        this.writer.setDaemon(true);
        this.writer.start();
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /** Connects to a listening peer, waiting at most {@code timeout} milliseconds. */
    public static SocketTransport connect(String host, int port, int timeout) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), timeout);
        LOG.info("Connected to a server");
        return new SocketTransport("socket:server", socket);
    }

    /** Wraps a socket a listener has accepted. */
    static SocketTransport accepted(Socket accepted) throws IOException {
        LOG.info("A client connected");
        return new SocketTransport("socket:client", accepted);
    }

    // ===============================================================
    // Transport
    // ===============================================================

    /**
     * Starts reading. No held queue is needed as on the loopback: bytes sent before
     * the reader starts wait in the kernel's buffer.
     */
    @Override
    public void onFrame(FrameHandler handler) {
        if (handler == null) {
            throw new IllegalArgumentException(
                    name + " needs a frame handler");
        }
        if (reader != null) {
            throw new IllegalStateException(
                    name + " already has a handler");
        }
        this.handler = handler;
        this.reader = new Thread(this::readLoop, "StrataNetRead-" + name.replace("socket:", ""));
        this.reader.setDaemon(true);
        this.reader.start();
    }

    @Override
    public void send(byte[] frame) {
        if (frame == null || frame.length == 0) {
            throw new IllegalArgumentException(
                    name + " cannot send an empty frame");
        }
        if (!open) {
            /*
             * Dropped rather than thrown, as the loopback drops: a peer disconnecting
             * between a caller's check and its send is ordinary.
             */
            return;
        }
        if (!outbound.offer(frame)) {
            LOG.error("{} has {} frames unsent; the peer is "
                    + "not reading, so the link is closed", name, OUTBOUND_CAPACITY);
            close();
        }
    }

    @Override
    public boolean isOpen() {
        return open;
    }

    /**
     * One-sided: the far end learns by reading end of stream. Closing the socket is
     * also what unblocks the reader.
     */
    @Override
    public void close() {
        if (!open) {
            return;
        }
        /*
         * Skipped when the writer is the caller: it reaches here from its own failure
         * path, and waiting for itself would be a deadlock.
         */
        if (Thread.currentThread() != writer) {
            awaitWritten();
        }
        open = false;
        try {
            socket.close();
        } catch (IOException ignored) {
            /* Already going away; there is nothing a failure here would change. */
        }
        pump.stop();
        LOG.debug("{}", name);
    }

    @Override
    public int outboundDepth() {
        return outbound.size();
    }

    /**
     * Waits, briefly, for the writer to finish and exit.
     *
     * <p>Joining the thread rather than watching the queue empty: a frame leaves the queue
     * when the writer picks it up, which is before it is written and well before it is
     * flushed, so an empty queue proves nothing about what reached the socket.
     */
    private void awaitWritten() {
        outbound.offer(CLOSE_SENTINEL);
        try {
            writer.join(CLOSE_DRAIN_MS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        if (writer.isAlive()) {
            LOG.warn("{} closed with {} frame(s) still unwritten",
                    name, outbound.size());
        }
    }

    @Override
    public String peerName() {
        return name;
    }

    // ===============================================================
    // The reader
    // ===============================================================

    private void readLoop() {
        FrameHandler target = handler;
        try {
            while (open) {
                int length;
                try {
                    length = VarInts.read(in);
                } catch (EOFException endOfStream) {
                    LOG.debug("{} peer disconnected", name);
                    break;
                }

                if (length <= 0 || length > PacketCodec.MAX_FRAME_BYTES) {
                    LOG.error("{} declared a frame of {} bytes; "
                            + "closing rather than reserving it", name, length);
                    break;
                }

                byte[] frame = new byte[length];
                try {
                    in.readFully(frame);
                } catch (EOFException truncated) {
                    LOG.warn("{} ended {} bytes into a frame; "
                            + "the link broke rather than closed", name, length);
                    break;
                }
                pump.post(() -> dispatch(target, frame));
            }
        } catch (IOException failed) {
            if (open) {
                LOG.warn("{} could not be read: {}",
                        name, failed.getMessage());
            }
        } catch (RuntimeException malformed) {
            LOG.error("{} sent something unreadable", name, malformed);
        } finally {
            close();
        }
    }

    /**
     * Hands one frame to the handler, on the pump. A handler that throws ends the link:
     * decoding is where a hostile frame is found, and carrying on would keep feeding a
     * peer that has proven it cannot be understood.
     */
    private void dispatch(FrameHandler target, byte[] frame) {
        try {
            target.onFrame(frame);
        } catch (RuntimeException e) {
            LOG.error("{} could not handle a frame; closing",
                    name, e);
            close();
        }
    }

    // ===============================================================
    // The writer
    // ===============================================================

    private void writeLoop() {
        try {
            while (true) {
                byte[] frame = outbound.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (frame == null) {
                    if (!open) {
                        break;
                    }
                    continue;
                }
                if (frame == CLOSE_SENTINEL) {
                    break;
                }
                VarInts.write(out, frame.length);
                out.write(frame);
                /*
                 * Per frame, not per batch: a buffered frame is a packet everything above
                 * thinks it sent, which is a latency bug wearing a network bug's clothes.
                 */
                out.flush();
            }
        } catch (IOException failed) {
            if (open) {
                LOG.warn("{} could not be written: {}",
                        name, failed.getMessage());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            close();
        }
    }
}
