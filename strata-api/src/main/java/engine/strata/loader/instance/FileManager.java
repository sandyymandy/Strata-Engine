package engine.strata.loader.instance;

import engine.strata.api.registry.Identifier;

import java.nio.file.Path;
import java.util.List;

/**
 * The single point of contact for path resolution in an engine instance.
 *
 * <p>Nothing outside this interface constructs a path by hand. Consumers take the
 * active implementation from {@link FileManagerContext#get()}, which is bound once
 * at boot, so a different deployment — or a sandboxed test — can supply its own
 * without anything else changing.
 *
 * <p>Anything namespaced is keyed by {@link Identifier}, so a plugin's files land
 * under its own namespace and cannot collide: {@code my_plugin:core} configures
 * under {@code configs/my_plugin/core/} and caches under
 * {@code .temp/cache/my_plugin/core/}.
 *
 * <pre>{@code
 * FileManager fm = FileManagerContext.get();
 * Path cfg = fm.pluginConfig(Identifier.of("my_plugin:core"), "settings.json");
 * }</pre>
 */
public interface FileManager {

    Path rootDir();

    /**
     * The one {@code game.zip} at the instance root — every instance holds exactly
     * one game.
     *
     * <p>Its manifest, icon and banner are read virtually through
     * {@link engine.strata.loader.resource.GameZipView}; nothing is extracted to
     * disk except plugins and addons that
     * {@link engine.strata.loader.instance.GameZipInstaller} has to provision.
     */
    Path gameZip();

    // ===============================================================
    // Plugins and add-ons
    // ===============================================================

    Path pluginsDir();

    /** @return the {@code .jar} files in {@code /plugins}, sorted; possibly empty. */
    List<Path> pluginJars();

    Path addonsDir();

    /** @return folders and {@code .zip} files in {@code /addons}, sorted; possibly empty. */
    List<Path> installedAddons();

    // ===============================================================
    // Saves
    // ===============================================================

    Path savesDir();

    /** {@code my_studio:demo} &rarr; {@code saves/my_studio/demo/}. */
    Path savesForGame(Identifier gameId);

    List<Path> saveSlots(Identifier gameId);

    // ===============================================================
    // Configs
    // ===============================================================

    Path configsDir();

    /** {@code "strata-base.json"} &rarr; {@code <root>/configs/strata-base.json}. */
    Path configFile(String filename);

    /**
     * A config file namespaced by the owning plugin, so two plugins may use the
     * same filename.
     *
     * <p>{@code (my_plugin:core, "settings.json")} &rarr;
     * {@code <root>/configs/my_plugin/core/settings.json}.
     */
    Path pluginConfig(Identifier pluginId, String filename);

    // ===============================================================
    // Temp
    // ===============================================================

    /** The hidden {@code .temp} directory, for transient work. */
    Path tempDir();

    Path tempSubDir(String subDir);

    /**
     * Temp space scoped to a category and a resource, namespaced like everything
     * else.
     *
     * <p>{@code ("cache", my_plugin:core)} &rarr;
     * {@code <root>/.temp/cache/my_plugin/core/}.
     */
    Path tempForIdentifier(String category, Identifier id);
}
