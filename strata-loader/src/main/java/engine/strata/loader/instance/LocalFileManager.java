package engine.strata.loader.instance;

import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Standard {@link FileManager} implementation for both graphical-client and
 * headless-server deployments, rooted at an OS-specific instance directory
 * resolved by {@link InstanceDirectory}.
 *
 * <p>Do not instantiate this class directly — use
 * {@link FileManagerContext#init(FileManager)} at boot and
 * {@link FileManagerContext#get()} everywhere else.
 */
public final class LocalFileManager implements FileManager {

    private static final Logger LOG = StrataLogger.get(LocalFileManager.class);

    private final InstanceDirectory instance;

    /**
     * @param instance the resolved and verified {@link InstanceDirectory} to
     *                 use as the root for all path resolution.
     */
    public LocalFileManager(InstanceDirectory instance) {
        this.instance = instance;
        LOG.info("[LocalFileManager] - Initialised - Root: {}", instance.root().toAbsolutePath());
    }

    // ===============================================================
    // Instance Root
    // ===============================================================

    @Override
    public Path rootDir() { return instance.root(); }

    // ===============================================================
    // Games
    // ===============================================================

    @Override
    public Path gamesDir() { return instance.games(); }

    @Override
    public Path gameDir(Identifier gameId) {
        return instance.games().resolve(gameId.toAssetBase());
    }

    @Override
    public Path gameManifest(Identifier gameId) {
        return gameDir(gameId).resolve("manifest.json");
    }

    @Override
    public List<Path> installedGames() {
        return listDirectories(instance.games(), "games");
    }

    // ===============================================================
    // Plugins
    // ===============================================================

    @Override
    public Path pluginsDir() { return instance.plugins(); }

    @Override
    public List<Path> pluginJars() {
        try (Stream<Path> stream = Files.list(instance.plugins())) {
            return stream
                .filter(p -> p.getFileName().toString().endsWith(".jar"))
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new StrataBootException(
                "[LocalFileManager] - Fatal - Failed to list plugin JARs: "
                + instance.plugins(), e);
        }
    }

    // ===============================================================
    // Add-ons
    // ===============================================================

    @Override
    public Path addonsDir() { return instance.addons(); }

    @Override
    public List<Path> installedAddons() {
        try (Stream<Path> stream = Files.list(instance.addons())) {
            return stream
                .filter(p -> Files.isDirectory(p)
                    || p.getFileName().toString().endsWith(".zip"))
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new StrataBootException(
                "[LocalFileManager] - Fatal - Failed to list add-ons: "
                + instance.addons(), e);
        }
    }

    // ===============================================================
    // Saves
    // ===============================================================

    @Override
    public Path savesDir() { return instance.saves(); }

    @Override
    public Path savesForGame(Identifier gameId) {
        return instance.saves().resolve(gameId.toAssetBase());
    }

    @Override
    public List<Path> saveSlots(Identifier gameId) {
        Path saveDir = savesForGame(gameId);
        if (!Files.exists(saveDir)) return List.of();
        return listDirectories(saveDir, "saves/" + gameId.toAssetBase());
    }

    // ===============================================================
    // Configs
    // ===============================================================

    @Override
    public Path configsDir() { return instance.configs(); }

    @Override
    public Path configFile(String filename) {
        return instance.configs().resolve(filename);
    }

    @Override
    public Path pluginConfig(Identifier pluginId, String filename) {
        return instance.configs().resolve(pluginId.toAssetBase()).resolve(filename);
    }

    // ===============================================================
    // Temp (Hidden)
    // ===============================================================

    @Override
    public Path tempDir() { return instance.temp(); }

    @Override
    public Path tempSubDir(String subDir) {
        return instance.temp().resolve(subDir);
    }

    @Override
    public Path tempForIdentifier(String category, Identifier id) {
        return instance.temp().resolve(category).resolve(id.toAssetBase());
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private List<Path> listDirectories(Path dir, String label) {
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                .filter(Files::isDirectory)
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new StrataBootException(
                "[LocalFileManager] - Fatal - Failed to list directory '"
                + label + "': " + dir, e);
        }
    }
}
