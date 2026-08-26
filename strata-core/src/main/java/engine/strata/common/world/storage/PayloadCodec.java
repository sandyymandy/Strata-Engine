package engine.strata.common.world.storage;

import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

// ===============================================================
// PayloadCodec
// ===============================================================

/**
 * The compression applied to a chunk payload before it reaches a region sector.
 *
 * <p>Every stored payload records which codec produced it, in two bits of the
 * region header entry, so the choice stays reversible: a codec can be added or
 * retired without a format version bump, because each payload says how to read
 * itself.
 *
 * <h2>Zstd only</h2>
 *
 * <p>{@link #ZSTD} is the one compressor. Deflate was briefly kept as a fallback
 * for a failed native load and has been removed: carrying a second codec meant two
 * encoders, two decoders and two sets of size characteristics to reason about, in
 * exchange for a path that would quietly halve compression on precisely the
 * machines least able to spare the disk. A native library that will not load is a
 * broken installation, and the right response is to say so at world open rather
 * than to degrade silently.
 *
 * <p>The failure is therefore surfaced by {@link #requireAvailable()}, which
 * {@code WorldStorage} calls while opening a world &mdash; on the caller's thread,
 * before any chunk can be queued &mdash; rather than letting the first save fail on
 * a background thread where the player would see nothing but a world that stopped
 * persisting.
 *
 * <h2>Stored form</h2>
 *
 * <p>A compressed blob is prefixed with the uncompressed length as a four-byte
 * big-endian integer. Zstd needs it to size its output buffer exactly, and it is
 * what makes the decompressed-size cap checkable <em>before</em> anything is
 * inflated, so a malformed or hostile payload cannot be turned into an enormous
 * allocation.
 */
enum PayloadCodec {

    /** Stored verbatim. Chosen automatically when compression would not shrink the payload. */
    NONE(0),

    /**
     * Deflate, retired.
     *
     * <p>The id stays claimed rather than being freed for reuse. A region written
     * during the window when Deflate was the fallback would otherwise decode as
     * whatever took the id next, which is worse than an error; this way it fails with
     * a message that names the cause.
     */
    RETIRED_DEFLATE(1),

    /** Zstandard via {@code zstd-jni}. The only compressor. */
    ZSTD(2);

    private static final Logger LOG = CoreLogger.get(PayloadCodec.class);

    /** Bits of the region header flags byte reserved for the codec id. */
    static final int ID_MASK = 0x03;

    /**
     * Hard ceiling on a decompressed payload, checked against the declared length
     * before any buffer is allocated.
     *
     * <p>A legitimate chunk payload is bounded by its palette plus a 32-bit index per
     * voxel, around 300 KiB at the absolute worst; this leaves generous headroom
     * while still refusing a length field that claims gigabytes.
     */
    private static final int MAX_DECOMPRESSED_BYTES = 1 << 20;

    /** Zstd's default level. Higher levels cost far more time for little further gain here. */
    private static final int ZSTD_LEVEL = 3;

    private final int id;

    PayloadCodec(int id) {
        this.id = id;
    }

    /** @return the two-bit id stored in the region header entry. */
    int id() {
        return id;
    }

    // ===============================================================
    // Availability
    // ===============================================================

    /**
     * Holder so the Zstd probe runs on first use rather than at class load, and
     * exactly once. Reaching the native library is the risky step, so it is done
     * inside a boundary that treats any failure &mdash; a missing class, a failed
     * {@code dlopen}, a linkage error &mdash; as "not available", and keeps the cause
     * to report rather than discarding it.
     */
    private static final class ZstdSupport {

        static final Throwable FAILURE = probe();

        private static Throwable probe() {
            try {
                byte[] sample = new byte[64];
                byte[] compressed = com.github.luben.zstd.Zstd.compress(sample, ZSTD_LEVEL);
                byte[] restored = com.github.luben.zstd.Zstd.decompress(compressed, sample.length);
                if (restored.length != sample.length) {
                    return new IllegalStateException("Zstd round trip returned " + restored.length
                            + " bytes for " + sample.length);
                }
                LOG.info("Zstd available; chunk payloads use it");
                return null;
            } catch (Throwable failure) {
                return failure;
            }
        }
    }

    /**
     * Fails unless the compressor is usable.
     *
     * <p>Called while a world is being opened, on the caller's thread, so a broken
     * installation surfaces there rather than as a background save thread that
     * silently stops persisting anything.
     *
     * @throws IllegalStateException if the Zstd native library could not be loaded.
     */
    static void requireAvailable() {
        if (ZstdSupport.FAILURE == null) {
            return;
        }
        throw new IllegalStateException(
                "Zstd could not be loaded, so chunks cannot be compressed "
                + "or read. This is the only supported compressor. Check that zstd-jni is on the "
                + "runtime classpath and that its native library can be extracted and loaded.",
                ZstdSupport.FAILURE);
    }

    /** @return the codec new payloads are written with. */
    static PayloadCodec preferred() {
        return ZSTD;
    }

    /**
     * Resolves a codec from its stored id.
     *
     * @param id the two-bit id from a region header entry.
     * @return the codec.
     * @throws IllegalArgumentException if the id is not one this build knows.
     */
    static PayloadCodec byId(int id) {
        for (PayloadCodec codec : values()) {
            if (codec.id == id) {
                return codec;
            }
        }
        throw new IllegalArgumentException(
                "Region entry names compression codec " + id
                + ", which this build does not implement");
    }

    // ===============================================================
    // Compression
    // ===============================================================

    /**
     * Compresses a payload, falling back to {@link #NONE} when compression does not
     * actually shrink it.
     *
     * @param raw the uncompressed payload.
     * @return the codec actually used and the bytes to store.
     */
    static Compressed compress(byte[] raw) {
        PayloadCodec codec = preferred();
        byte[] packed = codec.encode(raw);

        if (packed.length >= raw.length) {
            /*
             * A payload that does not shrink is one whose bytes are already dense —
             * a fully-varied chunk at 32-bit indices, say. Storing the compressed
             * form would cost sectors and a decompression pass for nothing.
             */
            return new Compressed(NONE, raw);
        }
        return new Compressed(codec, packed);
    }

    /**
     * The result of compressing a payload.
     *
     * @param codec the codec that produced {@code data}, to record in the header.
     * @param data  the bytes to store.
     */
    record Compressed(PayloadCodec codec, byte[] data) {
    }

    private byte[] encode(byte[] raw) {
        return switch (this) {
            case NONE -> raw;
            case ZSTD -> withLengthPrefix(raw.length,
                    com.github.luben.zstd.Zstd.compress(raw, ZSTD_LEVEL));
            case RETIRED_DEFLATE -> throw new IllegalStateException(
                    "Deflate has been retired and cannot encode");
        };
    }

    /**
     * Restores a stored payload.
     *
     * @param stored the bytes read from the region sector.
     * @return the uncompressed payload.
     * @throws IllegalArgumentException if the blob is truncated, declares an
     *                                  implausible size, or fails to decompress.
     */
    byte[] decompress(byte[] stored) {
        if (this == NONE) {
            return stored;
        }
        if (this == RETIRED_DEFLATE) {
            throw new IllegalArgumentException(
                    "This chunk was written with Deflate, which has been "
                    + "retired. It was only ever produced by builds where the Zstd native library "
                    + "failed to load; that chunk cannot be read and will regenerate.");
        }
        if (stored.length < Integer.BYTES) {
            throw new IllegalArgumentException(
                    this + " payload is " + stored.length
                    + " bytes, too short to carry its uncompressed length");
        }

        int uncompressedLength = ((stored[0] & 0xFF) << 24)
                | ((stored[1] & 0xFF) << 16)
                | ((stored[2] & 0xFF) << 8)
                | (stored[3] & 0xFF);

        /*
         * Checked before allocating anything. A length field is the one part of an
         * untrusted payload that can be turned into an out-of-memory condition
         * without the attacker supplying any of the data.
         */
        if (uncompressedLength < 0 || uncompressedLength > MAX_DECOMPRESSED_BYTES) {
            throw new IllegalArgumentException(
                    this + " payload declares an uncompressed length "
                    + "of " + uncompressedLength + " bytes, outside the plausible range of 0 to "
                    + MAX_DECOMPRESSED_BYTES);
        }

        byte[] body = new byte[stored.length - Integer.BYTES];
        System.arraycopy(stored, Integer.BYTES, body, 0, body.length);

        return com.github.luben.zstd.Zstd.decompress(body, uncompressedLength);
    }

    // ===============================================================
    // Framing
    // ===============================================================

    private static byte[] withLengthPrefix(int uncompressedLength, byte[] body) {
        byte[] framed = new byte[Integer.BYTES + body.length];
        framed[0] = (byte) (uncompressedLength >>> 24);
        framed[1] = (byte) (uncompressedLength >>> 16);
        framed[2] = (byte) (uncompressedLength >>> 8);
        framed[3] = (byte) uncompressedLength;
        System.arraycopy(body, 0, framed, Integer.BYTES, body.length);
        return framed;
    }
}
