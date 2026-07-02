package engine.strata.loader.instance;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import engine.strata.core.api.registry.Identifier;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * Central file system manager for a StrataEngine instance.
 *
 * <p>This is the <b>single point of contact</b> for all path resolution in the
 * engine. Nothing outside this class should hold a direct reference to
 * {@link InstanceDirectory} or construct paths manually — all consumers call
 * {@code FileManager.INSTANCE} instead.
 *
 * <p>{@link Identifier Identifiers} are used wherever a resource has a namespace,
 * ensuring that paths are derived consistently from the same system used by
 * registries and assets. For example, a plugin with id {@code my_plugin:core}
 * stores its config under {@code configs/my_plugin/core/} and its extracted
 * embedded add-on under {@code .temp/embedded/my_plugin/core/}.
 *
 * <p>Must be initialised exactly once at boot via {@link #init(InstanceDirectory)}
 * before any other system calls it.
 *
 * <p>Example usage:
 * <pre>{@code
 * // During boot:
 * FileManager.init(instanceDirectory);
 *
 * // Anywhere else:
 * Path jars          = FileManager.INSTANCE.pluginsDir();
 * Path manifest      = FileManager.INSTANCE.gameManifest(Identifier.of("my_game"));
 * Path cfg           = FileManager.INSTANCE.pluginConfig(Identifier.of("my_plugin:core"), "settings.json");
 * List<Path> saves   = FileManager.INSTANCE.saveSlots(Identifier.of("my_game"));
 * }</pre>
 */
public final class FileManager {

    private static final Logger LOG = StrataLogger.get(FileManager.class);

    /** The single shared instance. Populated by {@link #init(InstanceDirectory)}. */
    public static FileManager INSTANCE;

    private final InstanceDirectory instance;

    // ===============================================================
    // Initialisation
    // ===============================================================

    /**
     * Initialises the singleton {@link #INSTANCE}. Must be called once at boot,
     * immediately after {@link InstanceDirectory#resolve(String[])} returns.
     *
     * @param instance the resolved and verified {@link InstanceDirectory}.
     * @throws StrataBootException if called more than once.
     */
    public static void init(InstanceDirectory instance) {
        if (INSTANCE != null) {
            throw new StrataBootException(
                "[FileManager] - Fatal - init() called more than once. " +
                "FileManager is a singleton and must only be initialised at boot.");
        }
        INSTANCE = new FileManager(instance);
        LOG.info("[FileManager] - Initialised - Root: {}", instance.root().toAbsolutePath());
    }

    private FileManager(InstanceDirectory instance) {
        this.instance = instance;
    }

    // ===============================================================
    // Instance Root
    // ===============================================================

    /**
     * Returns the instance root directory.
     *
     * @return the root {@link Path} for this engine instance.
     */
    public Path rootDir() {
        return instance.root();
    }

    // ===============================================================
    // Games
    // ===============================================================

    /**
     * Returns the {@code /games} directory containing all installed game folders.
     *
     * @return the games directory {@link Path}.
     */
    public Path gamesDir() {
        return instance.games();
    }

    /**
     * Returns the root directory for a specific installed game, resolved by its
     * {@link Identifier}. The game folder name is derived from
     * {@link Identifier#toAssetBase()} ({@code namespace/path}).
     *
     * <p>Example: {@code Identifier.of("strata:demo")} → {@code games/strata/demo/}.
     *
     * @param gameId the game's {@link Identifier}.
     * @return the game's root directory {@link Path}.
     */
    public Path gameDir(Identifier gameId) {
        return instance.games().resolve(gameId.toAssetBase());
    }

    /**
     * Returns the {@code game_manifest.json} path for a specific game.
     *
     * @param gameId the game's {@link Identifier}.
     * @return the manifest file {@link Path}.
     */
    public Path gameManifest(Identifier gameId) {
        return gameDir(gameId).resolve("game_manifest.json");
    }

    /**
     * Lists all installed game directories directly inside {@code /games}.
     *
     * @return an unmodifiable list of game directory {@link Path Paths}; may be empty.
     * @throws StrataBootException if the games directory cannot be read.
     */
    public List<Path> installedGames() {
        return listDirectories(instance.games(), "games");
    }

    // ===============================================================
    // Plugins
    // ===============================================================

    /**
     * Returns the {@code /plugins} directory containing all plugin JARs.
     *
     * @return the plugins directory {@link Path}.
     */
    public Path pluginsDir() {
        return instance.plugins();
    }

    /**
     * Lists all plugin JAR files present in the {@code /plugins} directory.
     *
     * @return an unmodifiable sorted list of {@code .jar} {@link Path Paths}; may be empty.
     * @throws StrataBootException if the plugins directory cannot be read.
     */
    public List<Path> pluginJars() {
        try (Stream<Path> stream = Files.list(instance.plugins())) {
            return stream
                .filter(p -> p.getFileName().toString().endsWith(".jar"))
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new StrataBootException(
                "[FileManager] - Fatal - Failed to list plugin JARs: " + instance.plugins(), e);
        }
    }

    // ===============================================================
    // Add-ons
    // ===============================================================

    /**
     * Returns the {@code /addons} directory containing externally installed add-ons.
     *
     * @return the addons directory {@link Path}.
     */
    public Path addonsDir() {
        return instance.addons();
    }

    /**
     * Lists all add-on entries (folders or {@code .zip} files) in the
     * {@code /addons} directory, sorted by name.
     *
     * @return an unmodifiable list of add-on {@link Path Paths}; may be empty.
     * @throws StrataBootException if the addons directory cannot be read.
     */
    public List<Path> installedAddons() {
        try (Stream<Path> stream = Files.list(instance.addons())) {
            return stream
                .filter(p -> Files.isDirectory(p) || p.getFileName().toString().endsWith(".zip"))
                .sorted()
                .toList();
        } catch (IOException e) {
            throw new StrataBootException(
                "[FileManager] - Fatal - Failed to list add-ons: " + instance.addons(), e);
        }
    }

    // ===============================================================
    // Saves
    // ===============================================================

    /**
     * Returns the {@code /saves} directory containing all per-game save data.
     *
     * @return the saves directory {@link Path}.
     */
    public Path savesDir() {
        return instance.saves();
    }

    /**
     * Returns the save directory for a specific game, namespaced by its
     * {@link Identifier} via {@link Identifier#toAssetBase()}.
     *
     * <p>Example: {@code Identifier.of("strata:demo")} → {@code saves/strata/demo/}.
     *
     * @param gameId the game's {@link Identifier}.
     * @return the game's save directory {@link Path}.
     */
    public Path savesForGame(Identifier gameId) {
        return instance.saves().resolve(gameId.toAssetBase());
    }

    /**
     * Lists all save slot directories for a specific game.
     *
     * @param gameId the game's {@link Identifier}.
     * @return an unmodifiable list of save slot {@link Path Paths}; may be empty.
     * @throws StrataBootException if the save directory exists but cannot be read.
     */
    public List<Path> saveSlots(Identifier gameId) {
        Path saveDir = savesForGame(gameId);
        if (!Files.exists(saveDir)) return List.of();
        return listDirectories(saveDir, "saves/" + gameId.toAssetBase());
    }

    // ===============================================================
    // Configs
    // ===============================================================

    /**
     * Returns the {@code /configs} directory containing engine and plugin configs.
     *
     * @return the configs directory {@link Path}.
     */
    public Path configsDir() {
        return instance.configs();
    }

    /**
     * Returns the {@link Path} for a named config file inside {@code /configs}.
     *
     * <p>Example: {@code configFile("strata-base.json")} →
     * {@code <root>/configs/strata-base.json}.
     *
     * @param filename the config filename including extension.
     * @return the config file {@link Path}.
     */
    public Path configFile(String filename) {
        return instance.configs().resolve(filename);
    }

    /**
     * Returns the {@link Path} for a plugin-specific config file, namespaced by
     * the plugin's {@link Identifier} to prevent collisions between plugins.
     *
     * <p>The directory structure mirrors {@link Identifier#toAssetBase()}:
     * {@code configs/<namespace>/<path>/<filename>}.
     *
     * <p>Example: {@code pluginConfig(Identifier.of("my_plugin:core"), "settings.json")}
     * → {@code <root>/configs/my_plugin/core/settings.json}.
     *
     * @param pluginId the plugin's {@link Identifier}.
     * @param filename the config filename including extension.
     * @return the namespaced config file {@link Path}.
     */
    public Path pluginConfig(Identifier pluginId, String filename) {
        return instance.configs().resolve(pluginId.toAssetBase()).resolve(filename);
    }

    // ===============================================================
    // Temp (Hidden)
    // ===============================================================

    /**
     * Returns the hidden {@code .temp} directory used for transient engine
     * operations. This directory is hidden on all platforms.
     *
     * @return the hidden temp directory {@link Path}.
     */
    public Path tempDir() {
        return instance.temp();
    }

    /**
     * Returns a named subdirectory inside the hidden {@code .temp} directory.
     *
     * <p>Use {@link #tempForIdentifier(String, Identifier)} when the subdirectory
     * should be scoped to a specific plugin or resource.
     *
     * @param subDir the subdirectory name.
     * @return the temp subdirectory {@link Path}.
     */
    public Path tempSubDir(String subDir) {
        return instance.temp().resolve(subDir);
    }

    /**
     * Returns a temp subdirectory scoped to a specific category and resource
     * {@link Identifier}, using {@link Identifier#toAssetBase()} to derive the path.
     *
     * <p>This ensures temp paths mirror the same namespacing convention used
     * everywhere else in the engine.
     *
     * <p>Example: {@code tempForIdentifier("embedded", Identifier.of("my_plugin:core"))}
     * → {@code <root>/.temp/embedded/my_plugin/core/}.
     *
     * @param category a grouping label for the temp operation (e.g. {@code "embedded"}).
     * @param id       the {@link Identifier} of the resource being processed.
     * @return the scoped temp {@link Path}.
     */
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
                "[FileManager] - Fatal - Failed to list directory '" + label + "': " + dir, e);
        }
    }
}
