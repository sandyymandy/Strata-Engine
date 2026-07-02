package engine.strata.loader.instance;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.plugin.GameManifest;
import engine.strata.loader.resource.GameZipView;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Provisions missing plugins and addons from a game's {@code .zip} file into
 * the active instance directories.
 *
 * <p>When a game is launched, its {@link GameManifest} declares which plugins
 * and addons are required. If any of those are not already installed in the
 * instance's {@code /plugins} or {@code /addons} folders, this class locates
 * them inside the game zip and copies them in — without extracting the rest
 * of the zip.
 *
 * <p>The provisioning rules are:
 * <ol>
 *   <li>Check whether the required file already exists in the instance. If so,
 *       skip it — the player's existing version is preserved.</li>
 *   <li>If not present, look for it under {@code plugins/} or {@code addons/}
 *       inside the game zip and copy it into the instance folder.</li>
 *   <li>If the file is neither installed nor in the game zip, crash immediately
 *       with a descriptive {@link StrataBootException}.</li>
 * </ol>
 *
 * <p>Only the specific missing files are copied — this is <em>not</em> a full
 * zip extraction. The game zip itself is opened via {@link GameZipView} and
 * remains virtual throughout.
 *
 * <p>Requires {@link FileManagerContext} to be initialised before calling.
 */
public final class GameZipInstaller {

    private static final Logger LOG = StrataLogger.get(GameZipInstaller.class);

    private GameZipInstaller() {}

    // ===============================================================
    // Provisioning
    // ===============================================================

    /**
     * Ensures every plugin and addon declared in {@code manifest} is present
     * in the active instance. Missing files are provisioned from
     * {@code gameZipPath} if available.
     *
     * @param manifest    the selected game's parsed manifest.
     * @param gameZipPath path to the game's {@code .zip} file, or {@code null}
     *                    if the game was installed as an unpacked folder (no zip
     *                    available to provision from).
     * @throws StrataBootException if any required plugin or addon is missing from
     *                              both the instance and the game zip.
     */
    public static void provision(GameManifest manifest, Path gameZipPath) {
        FileManager fm = FileManagerContext.get();

        List<String> missingPlugins = findMissing(manifest.requiredPlugins(), fm.pluginsDir(), ".jar");
        List<String> missingAddons  = findMissing(manifest.requiredAddons(),  fm.addonsDir(),  null);

        if (missingPlugins.isEmpty() && missingAddons.isEmpty()) {
            LOG.info("[GameZipInstaller] - OK - All required plugins and addons are already installed.");
            return;
        }

        if (gameZipPath == null || !Files.exists(gameZipPath)) {
            throwMissingError(manifest, missingPlugins, missingAddons, null);
            return;
        }

        LOG.info("[GameZipInstaller] - Provisioning - {} missing plugin(s), {} missing addon(s) from '{}'.",
            missingPlugins.size(), missingAddons.size(), gameZipPath.getFileName());

        try (ZipFile zip = new ZipFile(gameZipPath.toFile())) {

            List<String> stillMissingPlugins = new ArrayList<>();
            List<String> stillMissingAddons  = new ArrayList<>();

            for (String pluginFile : missingPlugins) {
                String entry = GameZipView.PLUGINS_PREFIX + pluginFile;
                if (!copyEntry(zip, entry, fm.pluginsDir().resolve(pluginFile))) {
                    stillMissingPlugins.add(pluginFile);
                }
            }

            for (String addonFile : missingAddons) {
                String entry = GameZipView.ADDONS_PREFIX + addonFile;
                if (!copyEntry(zip, entry, fm.addonsDir().resolve(addonFile))) {
                    stillMissingAddons.add(addonFile);
                }
            }

            if (!stillMissingPlugins.isEmpty() || !stillMissingAddons.isEmpty()) {
                throwMissingError(manifest, stillMissingPlugins, stillMissingAddons, gameZipPath);
            }

        } catch (StrataBootException e) {
            throw e;
        } catch (IOException e) {
            throw new StrataBootException(
                "[GameZipInstaller] - Fatal - Failed to read game zip '"
                + gameZipPath.getFileName() + "' during provisioning.", e);
        }

        LOG.info("[GameZipInstaller] - Complete - All required plugins and addons are now installed.");
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Returns the filenames in {@code required} that are not present in
     * {@code instanceDir}. {@code extension} is appended to each name for
     * the disk check if non-null.
     */
    private static List<String> findMissing(List<String> required, Path instanceDir,
                                             String extension) {
        List<String> missing = new ArrayList<>();
        for (String name : required) {
            String filename = extension != null && !name.endsWith(extension)
                ? name + extension : name;
            if (!Files.exists(instanceDir.resolve(filename))) {
                missing.add(filename);
            }
        }
        return missing;
    }

    /**
     * Copies a single zip entry to {@code destination}. Returns {@code true}
     * if the entry existed and was copied, {@code false} if it was not in the zip.
     */
    private static boolean copyEntry(ZipFile zip, String entryPath, Path destination)
            throws IOException {
        ZipEntry entry = zip.getEntry(entryPath);
        if (entry == null) return false;

        Files.createDirectories(destination.getParent());
        try (InputStream in = zip.getInputStream(entry)) {
            Files.copy(in, destination, StandardCopyOption.REPLACE_EXISTING);
        }
        LOG.info("[GameZipInstaller] - Copied - '{}' → '{}'.", entryPath, destination.getFileName());
        return true;
    }

    private static void throwMissingError(GameManifest manifest,
                                          List<String> missingPlugins,
                                          List<String> missingAddons,
                                          Path gameZipPath) {
        StringBuilder sb = new StringBuilder();
        sb.append("[GameZipInstaller] - Fatal - Game '").append(manifest.gameName())
          .append("' (").append(manifest.gameId()).append(") cannot launch.");

        if (!missingPlugins.isEmpty()) {
            sb.append("\n  Missing plugins not installed and not found in game zip: ")
              .append(missingPlugins);
        }
        if (!missingAddons.isEmpty()) {
            sb.append("\n  Missing addons not installed and not found in game zip: ")
              .append(missingAddons);
        }
        if (gameZipPath != null) {
            sb.append("\n  Game zip searched: ").append(gameZipPath);
        } else {
            sb.append("\n  No game zip was available to provision from.");
        }
        sb.append("\n  Install the missing files manually into the instance's plugins/ or addons/ folder.");

        throw new StrataBootException(sb.toString());
    }
}
