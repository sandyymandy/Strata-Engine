package engine.strata.api.resource;

import engine.strata.api.registry.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Set;

/**
 * A single source of addon assets — a virtual "pack" that may be backed by
 * a folder on disk, a {@code .zip} file, or a directory inside a plugin JAR.
 *
 * <p>Assets inside a pack are addressed using the canonical path:
 * <pre>
 * {@code assets/<namespace>/<path>}
 * </pre>
 * which maps directly to {@code id.getResourcePath("assets")}.
 *
 * <p>Packs are never extracted — all access is via streaming {@link InputStream}.
 * The {@link ResourceManager} holds an ordered list of packs and returns the
 * first one that satisfies a given {@link Identifier} lookup.
 *
 * <p>Implementations must be thread-safe for read operations.
 */
public interface AddonPack {

    // ===============================================================
    // Identity
    // ===============================================================

    /**
     * Returns a human-readable name for this pack, used in log messages and
     * error reporting (e.g. {@code "my_plugin:core"} or
     * {@code "addons/cool_textures.zip"}).
     *
     * @return the pack's display name.
     */
    String name();

    // ===============================================================
    // Asset Access
    // ===============================================================

    /**
     * Returns {@code true} if this pack contains an asset for the given
     * {@link Identifier}, i.e. if the entry
     * {@code assets/<namespace>/<path>} exists inside it.
     *
     * @param id the asset identifier.
     * @return {@code true} if the asset exists in this pack.
     */
    boolean contains(Identifier id);

    /**
     * Opens a stream to the raw bytes of the asset identified by {@code id}.
     *
     * <p>The caller is responsible for closing the returned stream.
     *
     * @param id the asset identifier.
     * @return an {@link Optional} containing an open {@link InputStream},
     *         or empty if the asset does not exist in this pack.
     * @throws IOException if the underlying source cannot be read.
     */
    Optional<InputStream> open(Identifier id) throws IOException;

    // ===============================================================
    // Base-Rooted Resource Access
    // ===============================================================

    /**
     * Returns {@code true} if this pack contains a resource under an arbitrary
     * top-level base root, i.e. if the entry {@code id.getResourcePath(base)}
     * (which expands to {@code <base>/<namespace>/<path>}) exists inside it.
     *
     * <p>This generalizes {@link #contains(Identifier)}, which is fixed to the
     * {@code assets} root, so subsystems can address parallel roots such as
     * {@code shaders/<namespace>/<path>} without forcing everything under
     * {@code assets/}. Implementations must resolve the entry using
     * {@link Identifier#getResourcePath(String)} so the layout stays consistent
     * across every pack backing (folder, {@code .zip}, or in-JAR directory).
     *
     * @param base the top-level root segment, e.g. {@code "assets"} or {@code "shaders"}.
     * @param id   the resource identifier.
     * @return {@code true} if the resource exists in this pack.
     */
    boolean containsResource(String base, Identifier id);

    /**
     * Opens a stream to the raw bytes of a resource under an arbitrary top-level
     * base root ({@code <base>/<namespace>/<path>}).
     *
     * <p>This is the base-aware generalization of {@link #open(Identifier)}. The
     * caller is responsible for closing the returned stream.
     *
     * @param base the top-level root segment, e.g. {@code "assets"} or {@code "shaders"}.
     * @param id   the resource identifier.
     * @return an {@link Optional} containing an open {@link InputStream},
     *         or empty if the resource does not exist in this pack.
     * @throws IOException if the underlying source cannot be read.
     */
    Optional<InputStream> openResource(String base, Identifier id) throws IOException;

    /**
     * Returns {@code true} if this pack contains at least one resource anywhere
     * beneath the given top-level base root ({@code <base>/...}).
     *
     * <p>Unlike {@link #containsResource(String, Identifier)}, which tests a
     * single resource, this reports whether the pack participates in a root at
     * all. It is the primitive behind <em>pack-level</em> override semantics:
     * a subsystem such as the shader pipeline treats the highest-priority pack
     * that contains any resource under its root ({@code shaders/}) as the sole
     * owner of that root, ignoring lower packs entirely rather than merging
     * resources file-by-file.
     *
     * @param base the top-level root segment, e.g. {@code "shaders"}.
     * @return {@code true} if any entry exists beneath {@code <base>/}.
     */
    boolean hasResourcesUnder(String base);

    /**
     * Returns an immutable set of all asset {@link Identifier Identifiers}
     * present in this pack. Used by the {@link ResourceManager} for enumeration
     * (e.g. reloading all assets of a given type).
     *
     * @return all identifiers present in this pack.
     * @throws IOException if the underlying source cannot be listed.
     */
    Set<Identifier> listAssets() throws IOException;

    // ===============================================================
    // Lifecycle
    // ===============================================================

    /**
     * Releases any resources held by this pack (e.g. open
     * {@link java.util.zip.ZipFile} handles). Called by the
     * {@link ResourceManager} during shutdown or hot-swap reload.
     *
     * @throws IOException if cleanup fails.
     */
    void close() throws IOException;
}
