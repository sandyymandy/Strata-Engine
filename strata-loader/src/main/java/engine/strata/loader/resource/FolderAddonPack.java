package engine.strata.loader.resource;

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

    private static final String ASSET_PREFIX = "assets";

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
        return Files.isRegularFile(toPath(id));
    }

    @Override
    public Optional<InputStream> open(Identifier id) throws IOException {
        Path target = toPath(id);
        if (!Files.isRegularFile(target)) return Optional.empty();
        return Optional.of(Files.newInputStream(target));
    }

    @Override
    public Set<Identifier> listAssets() throws IOException {
        Path assetsDir = root.resolve(ASSET_PREFIX);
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

    private Path toPath(Identifier id) {
        return root.resolve(ASSET_PREFIX).resolve(id.namespace).resolve(id.path);
    }
}
