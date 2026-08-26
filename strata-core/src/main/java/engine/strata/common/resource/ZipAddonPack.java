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
 * An {@link AddonPack} backed by a {@code .zip} file on disk.
 *
 * <p>The zip is opened once on construction and kept open for the lifetime
 * of the pack session — assets are streamed directly from it with no
 * extraction. {@link #close()} must be called when the pack is no longer
 * needed (handled automatically by {@link engine.strata.common.resource.EngineResourceManager}).
 *
 * <p>Expected zip layout:
 * <pre>
 * my_addon.zip
 * └── assets/
 *     └── my_plugin/
 *         └── textures/
 *             └── entities/
 *                 └── cow.png
 * </pre>
 */
public final class ZipAddonPack implements AddonPack {

    private final String  packName;
    private final ZipFile zipFile;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Opens the given {@code .zip} as an addon pack.
     *
     * @param zipPath the path to the zip file on disk.
     * @throws IOException if the zip cannot be opened.
     */
    public ZipAddonPack(Path zipPath) throws IOException {
        this.packName = zipPath.getFileName().toString();
        this.zipFile  = new ZipFile(zipPath.toFile());
    }

    // ===============================================================
    // AddonPack Contract
    // ===============================================================

    @Override
    public String name() { return packName; }

    @Override
    public boolean contains(Identifier id) {
        return zipFile.getEntry(toEntryPath("assets", id)) != null;
    }

    @Override
    public Optional<InputStream> open(Identifier id) throws IOException {
        return openResource("assets", id);
    }

    @Override
    public boolean containsResource(String base, Identifier id) {
        return zipFile.getEntry(toEntryPath(base, id)) != null;
    }

    @Override
    public Optional<InputStream> openResource(String base, Identifier id) throws IOException {
        ZipEntry entry = zipFile.getEntry(toEntryPath(base, id));
        if (entry == null) return Optional.empty();
        return Optional.of(zipFile.getInputStream(entry));
    }

    @Override
    public boolean hasResourcesUnder(String base) {
        String prefix = base.endsWith("/") ? base : base + "/";
        var entries = zipFile.entries();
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
        zipFile.entries().asIterator().forEachRemaining(entry -> {
            String name = entry.getName();
            if (!entry.isDirectory() && name.startsWith("assets/")) {
                parseIdentifier(name.substring("assets/".length())).ifPresent(result::add);
            }
        });
        return Collections.unmodifiableSet(result);
    }

    @Override
    public void close() throws IOException {
        zipFile.close();
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Converts an {@link Identifier} to its canonical entry path under an
     * arbitrary base root: {@code <base>/<namespace>/<path>}, via
     * {@link Identifier#getResourcePath(String)}.
     *
     * @param base the top-level root segment (e.g. {@code "assets"} or {@code "shaders"}).
     * @param id   the resource identifier.
     * @return the zip entry path for the resource.
     */
    private static String toEntryPath(String base, Identifier id) {
        return id.getResourcePath(base);
    }

    /**
     * Parses a relative path of the form {@code <namespace>/<rest>} back
     * into an {@link Identifier}, returning empty on malformed input.
     */
    private static Optional<Identifier> parseIdentifier(String relative) {
        int slash = relative.indexOf('/');
        if (slash < 1 || slash == relative.length() - 1) return Optional.empty();
        String namespace = relative.substring(0, slash);
        String path      = relative.substring(slash + 1);
        if (!Identifier.isNamespaceValid(namespace) || !Identifier.isPathValid(path)) {
            return Optional.empty();
        }
        return Optional.of(Identifier.of(namespace, path));
    }
}
