package engine.strata.api.resource;

import engine.strata.api.registry.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;

/**
 * The engine's virtual asset filesystem.
 *
 * <p>All addon assets are surfaced through a single unified view regardless
 * of whether they come from a {@code .zip} on disk, an unpacked folder, or
 * an addon embedded inside a plugin JAR. No extraction ever happens —
 * everything is accessed as a stream from its original source.
 *
 * <p>The manager holds an ordered list of {@link AddonPack AddonPacks}.
 * When the same asset path exists in more than one pack, the pack that
 * appears <em>earlier</em> in the list (higher priority) wins. This is the
 * same override model used by Minecraft's resource pack system.
 *
 * <p>Asset lookup is always by {@link Identifier}. The canonical internal
 * path resolved for each identifier is:
 * <pre>
 * {@code assets/<namespace>/<path>}
 * </pre>
 *
 * <p>Example:
 * <pre>{@code
 * InputStream data = EngineResourceManager.INSTANCE
 *     .getAsset(Identifier.of("strata", "textures/entities/cow.png"))
 *     .orElseThrow(() -> new RuntimeException("missing asset"));
 * }</pre>
 *
 * <p>The instance is populated during Phase 2 (Load) by the Base Plugin
 * and is available for read access throughout the game session.
 */
public interface ResourceManager {

    // ===============================================================
    // Asset Lookup
    // ===============================================================

    /**
     * Returns an open {@link InputStream} for the asset identified by {@code id},
     * taking the first pack in priority order that contains it.
     *
     * <p>The caller is responsible for closing the returned stream.
     *
     * @param id the asset {@link Identifier}.
     * @return an {@link Optional} containing an open stream, or empty if
     *         no loaded pack contains the asset.
     * @throws IOException if a pack's underlying source cannot be read.
     */
    Optional<InputStream> getAsset(Identifier id) throws IOException;

    /**
     * Returns {@code true} if at least one loaded pack contains an asset for
     * the given {@link Identifier}.
     *
     * @param id the asset {@link Identifier}.
     * @return {@code true} if the asset exists in any pack.
     */
    boolean hasAsset(Identifier id);

    /**
     * Returns the name of the highest-priority pack that contains the given
     * asset, or {@link Optional#empty()} if none do. Useful for debugging
     * which pack is actually serving a given asset.
     *
     * @param id the asset {@link Identifier}.
     * @return the winning pack's {@link AddonPack#name()}, or empty.
     */
    Optional<String> getSourcePackName(Identifier id);

    // ===============================================================
    // Pack Management
    // ===============================================================

    /**
     * Returns the ordered list of all currently loaded {@link AddonPack AddonPacks},
     * highest priority first.
     *
     * @return an unmodifiable ordered list of packs.
     */
    List<AddonPack> packs();

    /**
     * Closes all loaded packs and clears the pack list, ready for a
     * hot-swap reload. Called by the engine during Phase 3 (Hot-Swap)
     * before re-executing Phase 2.
     *
     * @throws IOException if any pack's {@link AddonPack#close()} fails.
     */
    void unloadAll() throws IOException;
}
