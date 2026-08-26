package engine.strata.common.world.storage;

import engine.strata.api.data.DataContainer;
import engine.strata.api.version.VersionManifest;
import engine.strata.api.version.VersionReport;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

// ===============================================================
// WorldData
// ===============================================================

/**
 * The contents of {@code world.strdat}: everything about a world that is not a
 * chunk.
 *
 * <p>The seed is the load-bearing field. Only chunks a player edited are stored;
 * everything else is regenerated, which is what keeps a save proportional to what
 * was built rather than to how far someone walked. That trade only holds if the
 * seed round-trips exactly, because a world reopened with a different seed would
 * regenerate different terrain around the chunks that <em>were</em> saved, leaving
 * every edited chunk sitting in a landscape that no longer matches it.
 *
 * <p>{@code engineVersion} is recorded for diagnostics only and is deliberately not
 * checked on load. Save compatibility is governed by {@link SaveVersion}, which
 * moves independently of the engine's own version; gating loads on the engine
 * version would break every world on every release.
 *
 * @param worldName        the world's display name.
 * @param seed             the generation seed.
 * @param spawnX           spawn world X.
 * @param spawnY           spawn world Y.
 * @param spawnZ           spawn world Z.
 * @param createdMillis    when the world was first created.
 * @param lastPlayedMillis when it was last saved.
 * @param engineVersion    the engine build that last wrote it, for crash reports.
 * @param data             world-level addon data.
 */
public record WorldData(String worldName, long seed,
                        double spawnX, double spawnY, double spawnZ,
                        long createdMillis, long lastPlayedMillis,
                        String engineVersion, DataContainer data) {

    private static final Logger LOG = CoreLogger.get(WorldData.class);

    /** Leading magic, {@code "STRW"}. */
    private static final int MAGIC = 0x53545257;

    /** Recorded when the jar manifest carries no version, as in a developer run. */
    private static final String UNKNOWN_ENGINE_VERSION = "dev";

    /**
     * @return the engine build's version, read from the core jar's manifest, or
     *         {@code "dev"} when running from loose classes with no manifest. Purely
     *         diagnostic &mdash; nothing gates a load on it.
     */
    public static String currentEngineVersion() {
        String declared = WorldData.class.getPackage().getImplementationVersion();
        return declared == null ? UNKNOWN_ENGINE_VERSION : declared;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Creates the data for a brand-new world, stamped with this build's version.
     *
     * @param worldName the world's display name.
     * @param seed      the generation seed.
     * @param spawnX    spawn world X.
     * @param spawnY    spawn world Y.
     * @param spawnZ    spawn world Z.
     * @return the new world data.
     */
    public static WorldData create(String worldName, long seed,
                                   double spawnX, double spawnY, double spawnZ) {
        return create(worldName, seed, spawnX, spawnY, spawnZ, currentEngineVersion());
    }

    /**
     * Creates the data for a brand-new world.
     *
     * @param worldName     the world's display name.
     * @param seed          the generation seed.
     * @param spawnX        spawn world X.
     * @param spawnY        spawn world Y.
     * @param spawnZ        spawn world Z.
     * @param engineVersion the engine build creating it.
     * @return the new world data.
     */
    public static WorldData create(String worldName, long seed,
                                   double spawnX, double spawnY, double spawnZ,
                                   String engineVersion) {
        long now = System.currentTimeMillis();
        return new WorldData(worldName, seed, spawnX, spawnY, spawnZ,
                now, now, engineVersion, DataContainer.create());
    }

    /**
     * @param spawnX new spawn X.
     * @param spawnY new spawn Y.
     * @param spawnZ new spawn Z.
     * @return a copy with the spawn moved and the play time refreshed.
     */
    public WorldData withSpawn(double spawnX, double spawnY, double spawnZ) {
        return new WorldData(worldName, seed, spawnX, spawnY, spawnZ,
                createdMillis, System.currentTimeMillis(), engineVersion, data);
    }

    /** @return a copy stamped with the current time as its last-played moment. */
    public WorldData touched() {
        return new WorldData(worldName, seed, spawnX, spawnY, spawnZ,
                createdMillis, System.currentTimeMillis(), engineVersion, data);
    }

    // ===============================================================
    // Encoding
    // ===============================================================

    /**
     * @return the encoded form written to {@code world.strdat}.
     */
    public byte[] encode() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(128);
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeInt(SaveVersion.WORLD.current());
            out.writeUTF(worldName);
            out.writeLong(seed);
            out.writeDouble(spawnX);
            out.writeDouble(spawnY);
            out.writeDouble(spawnZ);
            out.writeLong(createdMillis);
            out.writeLong(lastPlayedMillis);
            out.writeUTF(engineVersion);

            /*
             * The manifest rides inside the data container, on a copy, so recording
             * it neither mutates the live container an addon is holding nor makes
             * engine bookkeeping visible to one.
             */
            byte[] encodedData = VersionManifest.current().writeTo(data.copy()).encode();
            out.writeInt(encodedData.length);
            out.write(encodedData);
        } catch (IOException e) {
            /* A ByteArrayOutputStream cannot fail; anything here is a genuine defect. */
            throw new UncheckedIOException(
                    "Encoding world data for '" + worldName + "' failed", e);
        }
        return bytes.toByteArray();
    }

    /**
     * Decodes {@code world.strdat}.
     *
     * <p>The single read point for world metadata, and therefore where a future
     * migration from an older {@link SaveVersion#WORLD} belongs.
     *
     * @param stored the stored bytes.
     * @return the decoded world data.
     * @throws IllegalArgumentException if the data is not world data, is truncated,
     *                                  or was written by an incompatible build.
     */
    public static WorldData decode(byte[] stored) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(stored))) {
            int magic = in.readInt();
            if (magic != MAGIC) {
                throw new IllegalArgumentException(
                        "Not a world data file (magic 0x"
                        + Integer.toHexString(magic) + ")");
            }
            int version = SaveVersion.WORLD.require(in.readInt());

            String worldName = in.readUTF();
            long seed = in.readLong();
            double spawnX = in.readDouble();
            double spawnY = in.readDouble();
            double spawnZ = in.readDouble();
            long created = in.readLong();
            long lastPlayed = in.readLong();
            String engineVersion = in.readUTF();

            /*
             * Version 1 predates the data container. It upgrades to an empty one,
             * which is exactly what a world that never carried any would hold — so an
             * older save loads and is written back at the current version with nothing
             * lost.
             */
            DataContainer data = DataContainer.create();
            if (version >= 2) {
                byte[] encodedData = new byte[in.readInt()];
                in.readFully(encodedData);
                data = DataContainer.decode(encodedData);

                /*
                 * Read the manifest before stripping it, and report anything the save
                 * expects that this build cannot provide. The check is here, at the
                 * first file a world opens, so a problem surfaces before any region is
                 * touched rather than part-way through streaming terrain.
                 */
                VersionReport report = VersionManifest.readFrom(data).inspect();
                if (!report.describe().isEmpty()) {
                    LOG.warn("Versions '{}' was written with formats that differ "
                            + "from this build:{}{}", worldName, System.lineSeparator(),
                            report.describe());
                }
                if (!report.isReadable()) {
                    throw new IllegalArgumentException(
                            "'" + worldName + "' cannot be opened by this "
                            + "build:" + System.lineSeparator() + report.describe());
                }
                VersionManifest.stripFrom(data);
            }

            return new WorldData(worldName, seed, spawnX, spawnY, spawnZ,
                    created, lastPlayed, engineVersion, data);
        } catch (IOException e) {
            throw new IllegalArgumentException(
                    "world.strdat is malformed or truncated", e);
        }
    }
}
