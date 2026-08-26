package engine.strata.common.resource;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * An {@link AddonPack} backed by an unpacked directory on disk.
 *
 * <p>Expected layout mirrors the zip layout, rooted at the given folder:
 * <pre>
 * my_addon/
 * └── assets/
 *     └── my_plugin/
 *         └── textures/
 *             └── entities/
 *                 └── cow.png
 * </pre>
 *
 * <p>No resources are held open — each {@link #open(Identifier)} call creates
 * a fresh stream. {@link #close()} is a no-op.
 */
public final class FolderAddonPack implements AddonPack {

    private final String packName;
    private final Path   root;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param root the root directory of the unpacked addon.
     */
    public FolderAddonPack(Path root) {
        this.packName = root.getFileName().toString();
        this.root     = root;
    }

    // ===============================================================
    // AddonPack Contract
    // ===============================================================

    @Override
    public String name() { return packName; }

    @Override
    public boolean contains(Identifier id) {
        return Files.isRegularFile(toPath("assets", id));
    }

    @Override
    public Optional<InputStream> open(Identifier id) throws IOException {
        return openResource("assets", id);
    }

    @Override
    public boolean containsResource(String base, Identifier id) {
        return Files.isRegularFile(toPath(base, id));
    }

    @Override
    public Optional<InputStream> openResource(String base, Identifier id) throws IOException {
        Path target = toPath(base, id);
        if (!Files.isRegularFile(target)) return Optional.empty();
        return Optional.of(Files.newInputStream(target));
    }

    @Override
    public boolean hasResourcesUnder(String base) {
        Path baseDir = root.resolve(base);
        if (!Files.isDirectory(baseDir)) return false;
        try (Stream<Path> walk = Files.walk(baseDir)) {
            return walk.anyMatch(Files::isRegularFile);
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public Set<Identifier> listAssets() throws IOException {
        Path assetsDir = root.resolve("assets");
        if (!Files.isDirectory(assetsDir)) return Set.of();

        Set<Identifier> result = new HashSet<>();
        try (Stream<Path> walk = Files.walk(assetsDir)) {
            walk.filter(Files::isRegularFile).forEach(file -> {
                String relative = assetsDir.relativize(file).toString()
                    .replace('\\', '/');
                int slash = relative.indexOf('/');
                if (slash < 1 || slash == relative.length() - 1) return;
                String namespace = relative.substring(0, slash);
                String path      = relative.substring(slash + 1);
                if (Identifier.isNamespaceValid(namespace) && Identifier.isPathValid(path)) {
                    result.add(Identifier.of(namespace, path));
                }
            });
        }
        return Collections.unmodifiableSet(result);
    }

    @Override
    public void close() {
        // No held resources — nothing to close.
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Resolves the on-disk path for a resource under the given base root,
     * expanding to {@code <root>/<base>/<namespace>/<path>} via
     * {@link Identifier#getResourcePath(String)}.
     *
     * @param base the top-level root segment (e.g. {@code "assets"} or {@code "shaders"}).
     * @param id   the resource identifier.
     * @return the resolved file path within this pack.
     */
    private Path toPath(String base, Identifier id) {
        return root.resolve(id.getResourcePath(base));
    }
}
