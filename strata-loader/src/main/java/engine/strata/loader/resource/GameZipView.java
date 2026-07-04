package engine.strata.loader.resource;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A read-only virtual view into a game's {@code .zip} file.
 *
 * <p>Game zips use the following root layout:
 * <pre>
 * my_game.zip
 * ├── game_manifest.json  ← parsed into GameManifest
 * ├── icon.png            ← launcher tile icon
 * ├── banner.png          ← launcher tile banner
 * ├── plugins/            ← plugin JARs bundled with the game
 * │   └── strata.base.jar
 * └── addons/             ← addon zips or folders bundled with the game
 *     └── base_assets.zip
 * </pre>
 *
 * <p>Nothing is extracted. All reads are via {@link InputStream} directly
 * from the open {@link ZipFile}. The launcher uses this class to read
 * {@code game_manifest.json}, {@code icon.png}, and {@code banner.png} for
 * its game selection UI. The loader uses it during boot to provision any
 * missing plugins or addons into the instance folders.
 *
 * <p>Must be closed after use to release the underlying {@link ZipFile}.
 */
public final class GameZipView implements Closeable {

    private static final Logger LOG = StrataLogger.get(GameZipView.class);

    public static final String MANIFEST_ENTRY = "game_manifest.json";
    public static final String ICON_ENTRY     = "icon.png";
    public static final String BANNER_ENTRY   = "banner.png";
    public static final String PLUGINS_PREFIX = "plugins/";
    public static final String ADDONS_PREFIX  = "addons/";

    private final Path    zipPath;
    private final ZipFile zipFile;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Opens the given game zip for virtual access.
     *
     * @param zipPath the path to the {@code .zip} file.
     * @throws StrataBootException if the zip cannot be opened.
     */
    public GameZipView(Path zipPath) {
        this.zipPath = zipPath;
        try {
            this.zipFile = new ZipFile(zipPath.toFile());
            LOG.debug("[GameZipView] - Opened - {}", zipPath.getFileName());
        } catch (IOException e) {
            throw new StrataBootException(
                "[GameZipView] - Fatal - Cannot open game zip: " + zipPath, e);
        }
    }

    // ===============================================================
    // Entry Access
    // ===============================================================

    /**
     * Returns whether the given entry path exists inside this zip.
     *
     * @param entryPath the root-relative entry path (e.g. {@code "game_manifest.json"}).
     * @return {@code true} if the entry exists.
     */
    public boolean hasEntry(String entryPath) {
        return zipFile.getEntry(entryPath) != null;
    }

    /**
     * Opens a stream to the given entry, or returns empty if it does not exist.
     * The caller is responsible for closing the returned stream.
     *
     * @param entryPath the root-relative entry path.
     * @return an {@link Optional} containing an open {@link InputStream}, or empty.
     * @throws IOException if the zip cannot be read.
     */
    public Optional<InputStream> open(String entryPath) throws IOException {
        ZipEntry entry = zipFile.getEntry(entryPath);
        if (entry == null) return Optional.empty();
        return Optional.of(zipFile.getInputStream(entry));
    }

    /**
     * Opens {@code game_manifest.json} from the zip root.
     *
     * @return an open {@link InputStream} to the manifest.
     * @throws StrataBootException if the manifest is missing.
     * @throws IOException if the zip cannot be read.
     */
    public InputStream openManifest() throws IOException {
        return open(MANIFEST_ENTRY).orElseThrow(() -> new StrataBootException(
            "[GameZipView] - Fatal - Game zip '" + zipPath.getFileName()
            + "' has no '" + MANIFEST_ENTRY + "' at its root."));
    }

    /**
     * Opens {@code icon.png} from the zip root, or returns empty if absent.
     *
     * @return an {@link Optional} containing an open stream to the icon.
     * @throws IOException if the zip cannot be read.
     */
    public Optional<InputStream> openIcon() throws IOException {
        return open(ICON_ENTRY);
    }

    /**
     * Opens {@code banner.png} from the zip root, or returns empty if absent.
     *
     * @return an {@link Optional} containing an open stream to the banner.
     * @throws IOException if the zip cannot be read.
     */
    public Optional<InputStream> openBanner() throws IOException {
        return open(BANNER_ENTRY);
    }

    /**
     * Returns the path this view was opened from.
     *
     * @return the game zip {@link Path}.
     */
    public Path zipPath() { return zipPath; }

    // ===============================================================
    // Lifecycle
    // ===============================================================

    @Override
    public void close() throws IOException {
        zipFile.close();
        LOG.debug("[GameZipView] - Closed - {}", zipPath.getFileName());
    }
}
