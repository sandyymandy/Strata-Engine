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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * Discovers all installed games in the instance {@code /games} directory and
 * selects one to boot.
 *
 * <p>Games may be present in two forms:
 * <ul>
 *   <li>A {@code .zip} file — the standard distribution format. The manifest,
 *       icon, and banner are read virtually via {@link GameZipView} without
 *       extracting anything. The zip path is stored on the returned
 *       {@link GameManifest} so the boot sequence can provision missing
 *       plugins/addons from it.</li>
 *   <li>An unpacked directory containing a {@code manifest.json} at its root —
 *       supported as a fallback for development or manual installation.</li>
 * </ul>
 *
 * <p>Selection priority:
 * <ol>
 *   <li>CLI argument {@code --game <namespace:path>} selects directly by id.</li>
 *   <li>If exactly one game is installed, it is selected automatically.</li>
 *   <li>Otherwise, a {@link StrataBootException} is thrown listing available ids.</li>
 * </ol>
 *
 * <p>Requires {@link FileManagerContext} to be initialised before calling.
 */
public final class GameSelector {

    private static final Logger LOG          = StrataLogger.get(GameSelector.class);
    private static final String ARG_GAME     = "--game";
    private static final String MANIFEST_FILE = "manifest.json";

    private GameSelector() {}

    // ===============================================================
    // Discovery
    // ===============================================================

    /**
     * Scans the games directory and returns all discovered {@link GameManifest GameManifests}.
     * Game zips are read virtually; no files are extracted.
     *
     * @return an unmodifiable list of discovered manifests; never empty.
     * @throws StrataBootException if no games are found or the directory cannot be read.
     */
    public static List<GameManifest> discoverAll() {
        Path gamesDir = FileManagerContext.get().gamesDir();
        List<GameManifest> manifests = new ArrayList<>();

        try (Stream<Path> entries = Files.list(gamesDir)) {
            entries.sorted().forEach(entry -> {
                GameManifest manifest = tryLoad(entry);
                if (manifest != null) {
                    manifests.add(manifest);
                    LOG.info("[GameSelector] - Found - Game '{}' ({}) from '{}'.",
                        manifest.gameName(), manifest.gameId(),
                        entry.getFileName());
                }
            });
        } catch (IOException e) {
            throw new StrataBootException(
                "[GameSelector] - Fatal - Failed to scan games directory: " + gamesDir, e);
        }

        if (manifests.isEmpty()) {
            throw new StrataBootException(
                "[GameSelector] - Fatal - No games found in: " + gamesDir.toAbsolutePath()
                + ". Install a game zip into the games/ folder.");
        }

        LOG.info("[GameSelector] - Complete - Discovered {} game(s).", manifests.size());
        return Collections.unmodifiableList(manifests);
    }

    // ===============================================================
    // Selection
    // ===============================================================

    /**
     * Selects one {@link GameManifest} from the discovered list.
     *
     * @param available the list returned by {@link #discoverAll()}.
     * @param args      the raw command-line arguments.
     * @return the selected {@link GameManifest}.
     * @throws StrataBootException if selection is ambiguous and no {@code --game} arg was provided.
     */
    public static GameManifest select(List<GameManifest> available, String[] args) {
        String requested = parseGameArg(args);

        if (requested != null) {
            return available.stream()
                .filter(m -> m.gameId().toString().equalsIgnoreCase(requested))
                .findFirst()
                .orElseThrow(() -> new StrataBootException(
                    "[GameSelector] - Fatal - No game with id '" + requested + "' found. "
                    + "Available: " + available.stream()
                        .map(m -> m.gameId().toString()).toList()));
        }

        if (available.size() == 1) {
            GameManifest selected = available.get(0);
            LOG.info("[GameSelector] - AutoSelected - Only one game installed: '{}' ({}).",
                selected.gameName(), selected.gameId());
            return selected;
        }

        throw new StrataBootException(
            "[GameSelector] - Fatal - Multiple games installed but no --game argument provided. "
            + "Pass --game <namespace:path> to select one. Available: "
            + available.stream().map(m -> m.gameId().toString()).toList());
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    /**
     * Attempts to load a {@link GameManifest} from a path that is either a
     * {@code .zip} or an unpacked directory. Returns {@code null} and logs a
     * warning if neither applies.
     */
    private static GameManifest tryLoad(Path entry) {
        String name = entry.getFileName().toString();

        // -- Game zip (primary format) --------------------------------
        if (name.endsWith(".zip") && Files.isRegularFile(entry)) {
            try (GameZipView view = new GameZipView(entry)) {
                InputStream stream = view.openManifest();
                return GameManifest.parse(stream, name, entry);
            } catch (StrataBootException e) {
                LOG.warn("[GameSelector] - Skipped - '{}': {}", name, e.getMessage());
                return null;
            } catch (IOException e) {
                LOG.warn("[GameSelector] - Skipped - '{}' could not be read: {}", name, e.getMessage());
                return null;
            }
        }

        // -- Unpacked directory (development / fallback) ---------------
        if (Files.isDirectory(entry)) {
            Path manifestPath = entry.resolve(MANIFEST_FILE);
            if (Files.exists(manifestPath)) {
                return GameManifest.load(manifestPath);
            }
            LOG.warn("[GameSelector] - Skipped - Directory '{}' has no manifest.json.", name);
            return null;
        }

        // Not a zip and not a directory — ignore silently.
        return null;
    }

    private static String parseGameArg(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_GAME.equals(args[i])) return args[i + 1];
        }
        return null;
    }
}
