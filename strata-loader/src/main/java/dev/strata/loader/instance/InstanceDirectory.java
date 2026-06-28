//==============================
// InstanceDirectory
//==============================
package dev.strata.loader.instance;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/*
 * Resolves and owns all directory paths for a StrataEngine instance.
 *
 * The instance root defaults to the OS roaming directory:
 *   Windows : %APPDATA%\.strataengine
 *   macOS   : ~/Library/Application Support/.strataengine
 *   Linux   : ~/.strataengine
 *
 * Every path can be overridden at launch via --gameDir <path>.
 * All paths use java.nio.file.Path — java.io.File is never used.
 */
public final class InstanceDirectory {

    private static final Logger LOG = StrataLogger.get(InstanceDirectory.class);

    /* CLI argument key for overriding the instance root. */
    public static final String ARG_GAME_DIR = "--gameDir";

    private final Path root;

    //==============================
    // Factory
    //==============================

    /*
     * Resolves the instance root from the provided CLI args array.
     * Falls back to the OS roaming directory if --gameDir is absent.
     */
    public static InstanceDirectory resolve(String[] args) {
        Path root = null;

        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_GAME_DIR.equals(args[i])) {
                root = Paths.get(args[i + 1]);
                LOG.info("[InstanceDirectory] - Resolved - Root overridden via CLI: {}", root.toAbsolutePath());
                break;
            }
        }

        if (root == null) {
            root = resolveOsDefault();
            LOG.info("[InstanceDirectory] - Resolved - Using OS default root: {}", root.toAbsolutePath());
        }

        return new InstanceDirectory(root);
    }

    private InstanceDirectory(Path root) {
        this.root = root;
        createDirectories();
    }

    //==============================
    // Directory Accessors
    //==============================

    /* The instance root directory. */
    public Path root()    { return root; }

    /* Directory containing installed game folders, each with a game_manifest.json. */
    public Path games()   { return root.resolve("games"); }

    /* Directory containing plugin JARs shared across all games in this instance. */
    public Path plugins() { return root.resolve("plugins"); }

    /* Directory containing add-on folders or zips. */
    public Path addons()  { return root.resolve("addons"); }

    /* Directory containing per-game save data. */
    public Path saves()   { return root.resolve("saves"); }

    /* Directory containing engine and plugin configuration files. */
    public Path configs() { return root.resolve("configs"); }

    /* Temporary directory used for extracting embedded add-ons from plugin JARs. */
    public Path temp()    { return root.resolve(".temp"); }

    //==============================
    // Initialisation
    //==============================

    private void createDirectories() {
        for (Path dir : new Path[]{ root, games(), plugins(), addons(), saves(), configs(), temp() }) {
            try {
                Files.createDirectories(dir);
            } catch (IOException e) {
                throw new StrataBootException(
                    "[InstanceDirectory] - Fatal - Failed to create directory: " + dir, e);
            }
        }
        LOG.info("[InstanceDirectory] - Ready - All instance directories verified.");
    }

    //==============================
    // OS Default Resolution
    //==============================

    private static Path resolveOsDefault() {
        String os = System.getProperty("os.name", "").toLowerCase();

        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null) return Paths.get(appData, ".strataengine");
            return Paths.get(System.getProperty("user.home"), "AppData", "Roaming", ".strataengine");
        }

        if (os.contains("mac")) {
            return Paths.get(System.getProperty("user.home"),
                "Library", "Application Support", ".strataengine");
        }

        /* Linux / other Unix */
        return Paths.get(System.getProperty("user.home"), ".strataengine");
    }
}
