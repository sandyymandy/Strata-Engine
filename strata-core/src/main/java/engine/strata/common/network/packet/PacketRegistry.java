package engine.strata.common.network.packet;

import engine.strata.api.registry.Identifier;
import engine.strata.common.network.ConnectionState;
import engine.strata.common.network.PacketFlow;
import engine.strata.common.network.context.PacketContext;
import engine.strata.common.registries.Registries;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// ===============================================================
// PacketRegistry
// ===============================================================

/**
 * Every packet, and the id each one travels under.
 *
 * <p>Packets are ordinary registry content, keyed by {@link Identifier} like blocks and
 * items. Wire ids are assigned to the whole table at once by {@link #freeze()}, in sorted
 * identifier order, so an id is a property of <em>which</em> packets are registered rather
 * than of the order they registered in. That distinction is what makes plugin-registered
 * packets possible: two machines load plugins in dependency-graph order and nothing
 * promises that order matches, while both can sort the same set the same way.
 *
 * <p>Ids never reach disk, so two ends disagreeing costs a refused connection rather than
 * a corrupted world. {@link #fingerprint()} is what makes that refusal possible: the
 * protocol version catches builds that disagree about a packet's shape, and the
 * fingerprint catches builds that hold a different set of them.
 */
public final class PacketRegistry {

    private static final List<PacketSpec<?, ?>> REGISTERED = new ArrayList<>();

    /** Indexed by wire id once frozen, and {@code null} until then. */
    private static PacketSpec<?, ?>[] byWireId;

    private static long fingerprint;

    private PacketRegistry() {
    }

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Registers what a packet declared about itself.
     *
     * @return the same spec, so a registration line reads as the statement it is.
     */
    public static <P extends Packet<?>, C extends PacketContext> PacketSpec<P, C> register(
            PacketSpec<P, C> spec) {
        if (spec == null) {
            throw new IllegalArgumentException(
                    "Cannot register nothing");
        }
        Identifier identifier = spec.identifier();
        if (byWireId != null) {
            throw new IllegalStateException(
                    identifier
                            + " registered after the table was frozen; every id would move");
        }
        for (PacketSpec<?, ?> existing : REGISTERED) {
            if (existing.identifier().equals(identifier)) {
                throw new IllegalStateException(
                        identifier + " is already registered");
            }
        }

        Registries.PACKET.register(identifier, spec);
        REGISTERED.add(spec);
        return spec;
    }

    // ===============================================================
    // Freezing
    // ===============================================================

    /**
     * Assigns every wire id and computes the fingerprint. Called once, after everything
     * that registers packets has run.
     */
    public static synchronized void freeze() {
        if (byWireId != null) {
            return;
        }
        List<PacketSpec<?, ?>> ordered = new ArrayList<>(REGISTERED);
        ordered.sort(Comparator.comparing(spec -> spec.identifier().toString()));

        for (int wireId = 0; wireId < ordered.size(); wireId++) {
            ordered.get(wireId).assignWireId(wireId);
        }
        fingerprint = fingerprintOf(ordered);
        byWireId = ordered.toArray(new PacketSpec<?, ?>[0]);
    }

    /**
     * FNV-1a over the sorted identifiers.
     *
     * <p>Spelled out rather than built from {@code hashCode} so that it is a property of
     * the bytes and not of a JDK's hashing: the two ends comparing it are separate
     * processes and may not be the same build of anything.
     */
    private static long fingerprintOf(List<PacketSpec<?, ?>> ordered) {
        final long offsetBasis = 0xcbf29ce484222325L;
        final long prime = 0x100000001b3L;

        long hash = offsetBasis;
        for (PacketSpec<?, ?> spec : ordered) {
            for (byte b : spec.identifier().toString().getBytes(StandardCharsets.UTF_8)) {
                hash = (hash ^ (b & 0xFF)) * prime;
            }
            hash = (hash ^ '\n') * prime;
        }
        return hash;
    }

    /**
     * @return a value both ends compute from the packets they registered, and which
     *         differs whenever their tables would assign ids differently.
     */
    public static long fingerprint() {
        ensureLoaded();
        return fingerprint;
    }

    // ===============================================================
    // Lookup
    // ===============================================================

    /**
     * Resolves an id read off the wire.
     *
     * @throws PacketFormatException if no such id exists, or it exists but does not
     *                               belong on this connection right now.
     */
    public static PacketSpec<?, ?> resolve(int wireId, ConnectionState state, PacketFlow flow) {
        ensureLoaded();
        if (wireId < 0 || wireId >= byWireId.length) {
            throw new PacketFormatException(
                    "Unknown packet id " + wireId + " (this build knows " + byWireId.length + ")");
        }
        PacketSpec<?, ?> spec = byWireId[wireId];
        if (spec.flow() != flow) {
            throw new PacketFormatException(
                    "Packet " + spec + " travels " + spec.flow()
                            + " and cannot be received by a side expecting " + flow);
        }
        if (spec.state() != state) {
            throw new PacketFormatException(
                    "Packet " + spec + " belongs to state " + spec.state()
                            + " but the connection is in " + state);
        }
        return spec;
    }

    /**
     * @return how many packets have registered, without building the table.
     *
     *         <p>Separate from {@link #count()} because the load check runs <em>during</em>
     *         loading: asking the frozen table how big it is is what triggers freezing it.
     */
    static int registeredCount() {
        return REGISTERED.size();
    }

    /** @return how many packets exist. */
    public static int count() {
        ensureLoaded();
        return byWireId.length;
    }

    /**
     * Ensures the table exists and is frozen.
     *
     * <p>The specs are static fields on the packets themselves, and {@link Packets} is
     * what loads them all. Anything decoding a frame before that would find an empty table
     * and reject every id as unknown, which reads as a protocol mismatch rather than the
     * initialisation order it is.
     */
    public static void ensureLoaded() {
        if (byWireId == null) {
            Packets.touch();
            freeze();
        }
    }
}
