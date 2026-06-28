package engine.strata.loader.instance;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Resolves and owns all directory paths for a StrataEngine instance.
 *
 * <p>The instance root defaults to the OS roaming directory:
 * <ul>
 *   <li>Windows: {@code %APPDATA%\.strataengine}</li>
 *   <li>macOS: {@code ~/Library/Application Support/.strataengine}</li>
 *   <li>Linux: {@code ~/.strataengine}</li>
 * </ul>
 *
 * <p>Every path can be overridden at launch via {@code --gameDir <path>}.
 * All paths use {@link java.nio.file.Path} — {@code java.io.File} is never used.
 */
public final class InstanceDirectory {

    private static final Logger LOG = StrataLogger.get(InstanceDirectory.class);

    /** CLI argument key for overriding the instance root. */
    public static final String ARG_GAME_DIR = "--gameDir";

    private final Path root;

    // ===============================================================
    // Factory
    // ===============================================================

    /**
     * Resolves the instance root from the provided CLI args array,
     * falling back to the OS roaming directory if {@code --gameDir} is absent.
     *
     * @param args the raw command-line arguments.
     * @return a fully initialised {@link InstanceDirectory}.
     */
    public static InstanceDirectory resolve(String[] args) {
        Path root = null;

        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_GAME_DIR.equals(args[i])) {
                root = Paths.get(args[i + 1]);
                LOG.info("[InstanceDirectory] - Resolved - Root overridden via CLI: {}",
                    root.toAbsolutePath());
                break;
            }
        }

        if (root == null) {
            root = resolveOsDefault();
            LOG.info("[InstanceDirectory] - Resolved - Using OS default root: {}",
                root.toAbsolutePath());
        }

        return new InstanceDirectory(root);
    }

    private InstanceDirectory(Path root) {
        this.root = root;
        createDirectories();
    }

    // ===============================================================
    // Directory Accessors
    // ===============================================================

    /** @return the instance root directory. */
    public Path root()    { return root; }

    /** @return directory containing installed game folders, each with a {@code game_manifest.json}. */
    public Path games()   { return root.resolve("games"); }

    /** @return directory containing plugin JARs shared across all games in this instance. */
    public Path plugins() { return root.resolve("plugins"); }

    /** @return directory containing add-on folders or zips. */
    public Path addons()  { return root.resolve("addons"); }

    /** @return directory containing per-game save data. */
    public Path saves()   { return root.resolve("saves"); }

    /** @return directory containing engine and plugin configuration files. */
    public Path configs() { return root.resolve("configs"); }

    /** @return temporary directory used for extracting embedded add-ons from plugin JARs. */
    public Path temp()    { return root.resolve(".temp"); }

    // ===============================================================
    // Initialisation
    // ===============================================================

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

    // ===============================================================
    // OS Default Resolution
    // ===============================================================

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

        // Linux / other Unix
        return Paths.get(System.getProperty("user.home"), ".strataengine");
    }
}
