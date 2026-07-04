package engine.strata.api.resource;

import engine.strata.api.registry.Identifier;

import java.io.IOException;
import java.nio.file.Path;

// ===============================================================
// AddonPackFactory
// ===============================================================

/**
 * Creates {@link AddonPack} instances from their backing sources.
 *
 * <p>The heavyweight, streaming {@link AddonPack} implementations live in
 * {@code strata-core}, but the Loader &mdash; which discovers addon sources
 * during boot &mdash; is decoupled from Core at compile time and therefore
 * cannot name those concrete classes. This factory is the seam: Core provides a
 * concrete factory, the Loader obtains it through {@link ResourceProvider} and
 * builds packs from the paths it discovers, never referencing a concrete pack
 * type directly.
 *
 * <p>Every pack produced streams from its source (a {@code .zip} on disk, an
 * unpacked folder, or an entry inside a plugin JAR). Nothing is extracted to
 * disk, preserving the virtual, memory-safe addon model.
 */
public interface AddonPackFactory {

    /**
     * Creates a pack backed by an on-disk {@code .zip} archive, streamed in
     * place without extraction.
     *
     * @param zipPath the path to the addon {@code .zip} file.
     * @return a streaming {@link AddonPack} over the archive.
     * @throws IOException if the archive cannot be opened.
     */
    AddonPack fromZip(Path zipPath) throws IOException;

    /**
     * Creates a pack backed by an unpacked folder on disk.
     *
     * @param folderPath the path to the addon folder.
     * @return a streaming {@link AddonPack} over the folder.
     * @throws IOException if the folder cannot be accessed.
     */
    AddonPack fromFolder(Path folderPath) throws IOException;

    /**
     * Creates a pack backed by an addon embedded inside a plugin JAR, streamed
     * directly from the JAR without extraction.
     *
     * @param jarPath   the path to the plugin JAR.
     * @param addonId   the identifier of the embedded addon within the JAR.
     * @param sourceName a human-readable source name (typically the owning plugin id).
     * @return a streaming {@link AddonPack} over the embedded addon.
     * @throws IOException if the JAR or embedded entry cannot be opened.
     */
    AddonPack fromJar(Path jarPath, Identifier addonId, String sourceName) throws IOException;
}
