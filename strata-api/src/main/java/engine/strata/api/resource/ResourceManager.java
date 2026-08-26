package engine.strata.api.resource;

import engine.strata.api.registry.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
 * InputStream data = ResourceProvider.resourceManager()
 *     .getAsset(Identifier.of("strata", "textures/entities/cow.png"))
 *     .orElseThrow(() -> new RuntimeException("missing asset"));
 * }</pre>
 *
 * <p>The concrete implementation lives in {@code strata-core} and is published
 * through {@link ResourceProvider}; it is populated during Phase 2 (Load) and
 * available for read access throughout the game session.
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

    // ===============================================================
    // Base-Rooted Resource Lookup
    // ===============================================================

    /**
     * Returns an open {@link InputStream} for a resource under an arbitrary
     * top-level base root, taking the first pack in priority order that
     * contains it.
     *
     * <p>Where {@link #getAsset(Identifier)} is fixed to the {@code assets} root
     * ({@code assets/<namespace>/<path>}), this resolves
     * {@code id.getResourcePath(base)} instead ({@code <base>/<namespace>/<path>}),
     * letting a subsystem address its own parallel root. For example the render
     * engine streams shaders from {@code shaders/<namespace>/<path>} via
     * {@code getResource("shaders", id)} rather than nesting them under
     * {@code assets/}.
     *
     * <p>The caller is responsible for closing the returned stream. The same
     * priority-order override rules as {@link #getAsset(Identifier)} apply: the
     * earliest pack containing the resource wins.
     *
     * @param base the top-level root segment, e.g. {@code "assets"} or {@code "shaders"}.
     * @param id   the resource {@link Identifier}.
     * @return an {@link Optional} containing an open stream, or empty if no
     *         loaded pack contains the resource.
     * @throws IOException if a pack's underlying source cannot be read.
     */
    Optional<InputStream> getResource(String base, Identifier id) throws IOException;

    /**
     * Returns {@code true} if at least one loaded pack contains a resource for
     * the given base root and {@link Identifier}.
     *
     * @param base the top-level root segment, e.g. {@code "assets"} or {@code "shaders"}.
     * @param id   the resource {@link Identifier}.
     * @return {@code true} if the resource exists in any pack.
     */
    boolean hasResource(String base, Identifier id);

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
    /**
     * Every asset any source holds under {@code directory} with this extension.
     *
     * <p>Lookup by identifier answers "give me this"; this answers "what is there", which
     * is what lets Java know what the data declares rather than only what it was told to
     * ask for. A block model directory holding four files nobody named is invisible
     * without it.
     *
     * @param directory the path under a namespace, such as {@code "materials/blocks"}.
     * @param extension the file extension, including the dot, such as {@code ".strmat"}.
     * @return the identifiers found, including the extension, across every source.
     * @throws IOException if a source cannot be walked.
     */
    Set<Identifier> listAssets(String directory, String extension) throws IOException;

    List<AddonPack> packs();

    /**
     * Adds a pack to the end of the priority list (lowest priority among those
     * already added). Callers mounting packs from highest to lowest priority use
     * this for each successive pack.
     *
     * @param pack the {@link AddonPack} to add.
     */
    void addPack(AddonPack pack);

    /**
     * Inserts a pack at the front of the priority list (highest priority),
     * overriding everything already loaded.
     *
     * @param pack the {@link AddonPack} to prepend.
     */
    void addPackFirst(AddonPack pack);

    /**
     * Closes all loaded packs and clears the pack list, ready for a
     * hot-swap reload. Called by the engine during Phase 3 (Hot-Swap)
     * before re-executing Phase 2.
     *
     * @throws IOException if any pack's {@link AddonPack#close()} fails.
     */
    void unloadAll() throws IOException;
}
