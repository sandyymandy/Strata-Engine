package engine.strata.loader.instance;

import engine.strata.api.registry.Identifier;

import java.nio.file.Path;
import java.util.List;

/**
 * Central file system service contract for a StrataEngine instance.
 *
 * <p>This is the <b>single point of contact</b> for all path resolution in the
 * engine. Nothing outside this interface should construct paths manually —
 * all consumers obtain the active implementation via
 * {@link FileManagerContext#get()} and call methods on it.
 *
 * <p>The interface design allows different implementations to be bound at
 * boot time depending on the deployment environment:
 * <ul>
 *   <li>{@link LocalFileManager} — the standard implementation for both
 *       graphical-client and headless-server deployments, rooted at an
 *       OS-specific instance directory.</li>
 *   <li>Future: an in-memory or sandboxed implementation for integration
 *       tests or isolated plugin sandboxes.</li>
 * </ul>
 *
 * <p>The active implementation is set once at boot via
 * {@link FileManagerContext#init(FileManager)} and retrieved anywhere
 * thereafter via {@link FileManagerContext#get()}.
 *
 * <p>{@link Identifier Identifiers} are used wherever a resource has a
 * namespace, ensuring that paths are derived consistently from the same
 * system used by registries and assets. For example, a plugin
 * {@code my_plugin:core} stores its config under
 * {@code configs/my_plugin/core/} and its extracted embedded add-on under
 * {@code .temp/cache/my_plugin/core/}.
 *
 * <p>Example usage:
 * <pre>{@code
 * FileManager fm = FileManagerContext.get();
 * Path jars     = fm.pluginsDir();
 * Path manifest = fm.gameManifest(Identifier.of("my_studio:my_game"));
 * Path cfg      = fm.pluginConfig(Identifier.of("my_plugin:core"), "settings.json");
 * }</pre>
 */
public interface FileManager {

    // ===============================================================
    // Instance Root
    // ===============================================================

    /**
     * Returns the instance root directory.
     *
     * @return the root {@link Path} for this engine instance.
     */
    Path rootDir();

    // ===============================================================
    // Games
    // ===============================================================

    /**
     * Returns the {@code /games} directory containing all installed game folders.
     *
     * @return the games directory {@link Path}.
     */
    Path gamesDir();

    /**
     * Returns the root directory for a specific installed game, resolved from
     * its {@link Identifier} via {@link Identifier#toAssetBase()}.
     *
     * <p>Example: {@code Identifier.of("my_studio:demo")} →
     * {@code games/my_studio/demo/}.
     *
     * @param gameId the game's {@link Identifier}.
     * @return the game's root directory {@link Path}.
     */
    Path gameDir(Identifier gameId);

    /**
     * Returns the {@code manifest.json} path for a specific game installed
     * as an unpacked directory. For zip-based games, use
     * {@link engine.strata.loader.resource.GameZipView} to read the manifest
     * directly from the zip without this path.
     *
     * @param gameId the game's {@link Identifier}.
     * @return the manifest file {@link Path} inside the unpacked game folder.
     */
    Path gameManifest(Identifier gameId);

    /**
     * Lists all installed game directories directly inside {@code /games}.
     *
     * @return an unmodifiable sorted list of game directory {@link Path Paths};
     *         may be empty.
     */
    List<Path> installedGames();

    // ===============================================================
    // Plugins
    // ===============================================================

    /**
     * Returns the {@code /plugins} directory containing all plugin JARs.
     *
     * @return the plugins directory {@link Path}.
     */
    Path pluginsDir();

    /**
     * Lists all plugin JAR files present in the {@code /plugins} directory.
     *
     * @return an unmodifiable sorted list of {@code .jar} {@link Path Paths};
     *         may be empty.
     */
    List<Path> pluginJars();

    // ===============================================================
    // Add-ons
    // ===============================================================

    /**
     * Returns the {@code /addons} directory containing externally installed add-ons.
     *
     * @return the addons directory {@link Path}.
     */
    Path addonsDir();

    /**
     * Lists all add-on entries (folders or {@code .zip} files) in {@code /addons},
     * sorted by name.
     *
     * @return an unmodifiable list of add-on {@link Path Paths}; may be empty.
     */
    List<Path> installedAddons();

    // ===============================================================
    // Saves
    // ===============================================================

    /**
     * Returns the {@code /saves} directory containing all per-game save data.
     *
     * @return the saves directory {@link Path}.
     */
    Path savesDir();

    /**
     * Returns the save directory for a specific game, namespaced by its
     * {@link Identifier} via {@link Identifier#toAssetBase()}.
     *
     * <p>Example: {@code Identifier.of("my_studio:demo")} →
     * {@code saves/my_studio/demo/}.
     *
     * @param gameId the game's {@link Identifier}.
     * @return the game's save directory {@link Path}.
     */
    Path savesForGame(Identifier gameId);

    /**
     * Lists all save slot directories for a specific game.
     *
     * @param gameId the game's {@link Identifier}.
     * @return an unmodifiable list of save slot {@link Path Paths}; may be empty.
     */
    List<Path> saveSlots(Identifier gameId);

    // ===============================================================
    // Configs
    // ===============================================================

    /**
     * Returns the {@code /configs} directory containing engine and plugin configs.
     *
     * @return the configs directory {@link Path}.
     */
    Path configsDir();

    /**
     * Returns the {@link Path} for a named config file inside {@code /configs}.
     *
     * <p>Example: {@code configFile("strata-base.json")} →
     * {@code <root>/configs/strata-base.json}.
     *
     * @param filename the config filename including extension.
     * @return the config file {@link Path}.
     */
    Path configFile(String filename);

    /**
     * Returns the {@link Path} for a plugin-specific config file, namespaced
     * by the plugin's {@link Identifier} to prevent collisions.
     *
     * <p>Example: {@code pluginConfig(Identifier.of("my_plugin:core"), "settings.json")}
     * → {@code <root>/configs/my_plugin/core/settings.json}.
     *
     * @param pluginId the plugin's {@link Identifier}.
     * @param filename the config filename including extension.
     * @return the namespaced config file {@link Path}.
     */
    Path pluginConfig(Identifier pluginId, String filename);

    // ===============================================================
    // Temp (Hidden)
    // ===============================================================

    /**
     * Returns the hidden {@code .temp} directory used for transient engine
     * operations.
     *
     * @return the hidden temp directory {@link Path}.
     */
    Path tempDir();

    /**
     * Returns a named subdirectory inside the hidden {@code .temp} directory.
     *
     * @param subDir the subdirectory name.
     * @return the temp subdirectory {@link Path}.
     */
    Path tempSubDir(String subDir);

    /**
     * Returns a temp subdirectory scoped to a specific category and resource
     * {@link Identifier}, using {@link Identifier#toAssetBase()} to derive
     * the path — mirroring the namespacing convention used everywhere else.
     *
     * <p>Example: {@code tempForIdentifier("cache", Identifier.of("my_plugin:core"))}
     * → {@code <root>/.temp/cache/my_plugin/core/}.
     *
     * @param category a grouping label for the temp operation (e.g. {@code "cache"}).
     * @param id       the {@link Identifier} of the resource being processed.
     * @return the scoped temp {@link Path}.
     */
    Path tempForIdentifier(String category, Identifier id);
}
