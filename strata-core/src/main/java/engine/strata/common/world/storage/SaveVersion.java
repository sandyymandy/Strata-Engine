package engine.strata.common.world.storage;

import engine.strata.api.registry.Identifier;
import engine.strata.api.version.FormatVersion;

// ===============================================================
// SaveVersion
// ===============================================================

/**
 * The stored structures a world is made of, and how far back each can be read.
 *
 * <p>Save compatibility is not one version but several, because the pieces move
 * independently: the world metadata, the region container, and the per-chunk payload
 * each change for their own reasons, and coupling them would force a full world
 * rewrite whenever any one of them moved.
 *
 * <p>The engine version is deliberately not among them. A save written by any build
 * must load in any other whose format revisions it understands; tying data
 * compatibility to the engine's own version would break every world on every
 * release. The engine version is recorded in {@code world.strdat} for crash reports
 * and nothing reads it back.
 *
 * <p>Declaring the formats here also registers them, which is what lets a world's
 * {@code VersionManifest} be inspected as a whole before anything is opened.
 */
public final class SaveVersion {

    /**
     * {@code world.strdat} &mdash; seed, spawn, timestamps, world-level data.
     *
     * <p>1: the fixed header alone.
     * <p>2: adds a data container, and with it the version manifest.
     */
    public static final FormatVersion WORLD = FormatVersion.register(
            Identifier.ofEngine("world"), "world.strdat", 2, 1);

    /**
     * The {@code .strregion} container: header layout, entry width, sector size.
     *
     * <p>1: 4096 eight-byte entries, 4 KiB sectors, copy-on-write allocation.
     */
    public static final FormatVersion REGION = FormatVersion.register(
            Identifier.ofEngine("region"), "region file", 1, 1);

    /**
     * The per-chunk payload inside a region sector.
     *
     * <p>1: palette of global state ids, bit-packed indices, and a section tail.
     */
    public static final FormatVersion CHUNK = FormatVersion.register(
            Identifier.ofEngine("chunk"), "chunk payload", 1, 1);

    private SaveVersion() {
    }
}
