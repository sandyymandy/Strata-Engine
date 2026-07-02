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
 *
 * <p>The {@code .temp} directory is marked hidden on all platforms. On Windows
 * this requires an explicit {@code dos:hidden} attribute since the {@code .}
 * prefix alone does not hide files on that OS.
 */
public final class InstanceDirectory {

    private static final Logger LOG = StrataLogger.get(InstanceDirectory.class);

    /** CLI argument key for overriding the instance root. */
    public static final String ARG_GAME_DIR = "--gameDir";

    private static final String TEMP_DIR_NAME = ".temp";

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

    /**
     * Returns the hidden temp directory used for transient operations such as
     * extracting embedded add-ons from plugin JARs.
     *
     * <p>Hidden on all platforms — the {@code .} prefix covers Unix/macOS;
     * the {@code dos:hidden} attribute is applied explicitly on Windows.
     *
     * @return the hidden {@code .temp} directory {@link Path}.
     */
    public Path temp()    { return root.resolve(TEMP_DIR_NAME); }

    // ===============================================================
    // Initialisation
    // ===============================================================

    private void createDirectories() {
        Path[] dirs = { root, games(), plugins(), addons(), saves(), configs() };
        for (Path dir : dirs) {
            createDir(dir, false);
        }
        // Temp is created separately so we can mark it hidden.
        createDir(temp(), true);
        LOG.info("[InstanceDirectory] - Ready - All instance directories verified.");
    }

    private void createDir(Path dir, boolean hidden) {
        try {
            boolean existed = Files.exists(dir);
            Files.createDirectories(dir);

            if (hidden && !existed) {
                applyHiddenAttribute(dir);
            }
        } catch (IOException e) {
            throw new StrataBootException(
                "[InstanceDirectory] - Fatal - Failed to create directory: " + dir, e);
        }
    }

    private static void applyHiddenAttribute(Path dir) {
        // The '.' prefix handles Unix/macOS. On Windows we must set the attribute explicitly.
        String os = System.getProperty("os.name", "").toLowerCase();
        if (!os.contains("win")) return;

        try {
            Files.setAttribute(dir, "dos:hidden", true);
            LOG.debug("[InstanceDirectory] - Hidden - Applied dos:hidden to: {}", dir);
        } catch (IOException e) {
            // Non-fatal — the directory still works, it just won't be visually hidden.
            LOG.warn("[InstanceDirectory] - Warning - Could not apply dos:hidden to '{}': {}",
                dir, e.getMessage());
        }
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
