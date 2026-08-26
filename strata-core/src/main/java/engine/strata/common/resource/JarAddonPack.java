package engine.strata.common.resource;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * An {@link AddonPack} that reads assets embedded inside a plugin JAR,
 * streaming them directly without copying to a temp directory.
 *
 * <p>The embedded addon's root inside the JAR is specified at construction
 * via an {@link Identifier} whose {@link Identifier#toPath()} form
 * ({@code namespace/path}) becomes the in-JAR directory prefix. Only entries
 * under that prefix that also contain an {@code assets/} sub-structure are
 * exposed.
 *
 * <p>Example: plugin declares {@code "embedded_addon": "my_plugin:assets"}.
 * The prefix becomes {@code my_plugin/assets/}. A JAR entry at
 * {@code my_plugin/assets/assets/my_plugin/textures/stone.png} is served
 * as {@code Identifier.of("my_plugin", "textures/stone.png")}.
 *
 * <p>The JAR is kept open for streaming. {@link #close()} releases the handle.
 */
public final class JarAddonPack implements AddonPack {

    private final String  packName;
    private final ZipFile jarFile;
    private final String  jarPrefix;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Opens a plugin JAR and mounts the embedded addon rooted at
     * {@code addonId.toPath() + "/"} inside it.
     *
     * @param jarPath  the path to the plugin JAR file.
     * @param addonId  the {@link Identifier} declaring the embedded addon root.
     * @param pluginId a display name for the owning plugin (used in {@link #name()}).
     * @throws IOException if the JAR cannot be opened.
     */
    public JarAddonPack(Path jarPath, Identifier addonId, String pluginId) throws IOException {
        this.packName  = pluginId + " (embedded: " + addonId + ")";
        this.jarFile   = new ZipFile(jarPath.toFile());
        String base    = addonId.toPath();
        this.jarPrefix = base.endsWith("/") ? base : base + "/";
    }

    // ===============================================================
    // AddonPack Contract
    // ===============================================================

    @Override
    public String name() { return packName; }

    @Override
    public boolean contains(Identifier id) {
        return jarFile.getEntry(toEntryPath("assets", id)) != null;
    }

    @Override
    public Optional<InputStream> open(Identifier id) throws IOException {
        return openResource("assets", id);
    }

    @Override
    public boolean containsResource(String base, Identifier id) {
        return jarFile.getEntry(toEntryPath(base, id)) != null;
    }

    @Override
    public Optional<InputStream> openResource(String base, Identifier id) throws IOException {
        ZipEntry entry = jarFile.getEntry(toEntryPath(base, id));
        if (entry == null) return Optional.empty();
        return Optional.of(jarFile.getInputStream(entry));
    }

    @Override
    public boolean hasResourcesUnder(String base) {
        String prefix = jarPrefix + (base.endsWith("/") ? base : base + "/");
        var entries = jarFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory() && entry.getName().startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Set<Identifier> listAssets() {
        Set<Identifier> result = new HashSet<>();
        String fullPrefix = jarPrefix + "assets/";

        jarFile.entries().asIterator().forEachRemaining(entry -> {
            if (entry.isDirectory()) return;
            String name = entry.getName();
            if (!name.startsWith(fullPrefix)) return;

            String relative = name.substring(fullPrefix.length());
            int slash = relative.indexOf('/');
            if (slash < 1 || slash == relative.length() - 1) return;

            String namespace = relative.substring(0, slash);
            String path      = relative.substring(slash + 1);
            if (Identifier.isNamespaceValid(namespace) && Identifier.isPathValid(path)) {
                result.add(Identifier.of(namespace, path));
            }
        });
        return Collections.unmodifiableSet(result);
    }

    @Override
    public void close() throws IOException {
        jarFile.close();
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Converts an {@link Identifier} to its full in-JAR entry path under an
     * arbitrary base root: {@code <jarPrefix><base>/<namespace>/<path>}, via
     * {@link Identifier#getResourcePath(String)}.
     *
     * @param base the top-level root segment (e.g. {@code "assets"} or {@code "shaders"}).
     * @param id   the resource identifier.
     * @return the in-JAR entry path for the resource.
     */
    private String toEntryPath(String base, Identifier id) {
        return jarPrefix + id.getResourcePath(base);
    }
}
