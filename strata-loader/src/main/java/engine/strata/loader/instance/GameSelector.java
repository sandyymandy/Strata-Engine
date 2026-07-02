package engine.strata.loader.instance;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.plugin.GameManifest;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/**
 * Scans the instance {@code /games} directory for installed games and resolves
 * which one the engine should boot into.
 *
 * <p>Each game lives in its own subdirectory containing a
 * {@code game_manifest.json}:
 * <pre>
 * .strataengine/
 *   games/
 *     my_awesome_game/
 *       game_manifest.json
 *     another_game/
 *       game_manifest.json
 * </pre>
 *
 * <p>Selection priority:
 * <ol>
 *   <li>CLI argument {@code --game <game-id>} selects directly.</li>
 *   <li>If exactly one game is installed, it is selected automatically.</li>
 *   <li>Otherwise, a {@link StrataBootException} is thrown listing available ids.</li>
 * </ol>
 *
 * <p>Requires {@link FileManager} to be initialised before calling.
 */
public final class GameSelector {

    private static final Logger LOG      = StrataLogger.get(GameSelector.class);
    private static final String ARG_GAME = "--game";
    private static final String MANIFEST = "game_manifest.json";

    private GameSelector() {}

    // ===============================================================
    // Discovery
    // ===============================================================

    /**
     * Scans the games directory via {@link FileManager} and returns all
     * discovered {@link GameManifest GameManifests}.
     *
     * @return an unmodifiable list of discovered manifests; never empty.
     * @throws StrataBootException if no games are found or the directory cannot be read.
     */
    public static List<GameManifest> discoverAll() {
        Path gamesDir = FileManager.INSTANCE.gamesDir();
        List<GameManifest> manifests = new ArrayList<>();

        try (Stream<Path> entries = Files.list(gamesDir)) {
            entries.filter(Files::isDirectory)
                   .sorted()
                   .forEach(gameDir -> {
                       Path manifestPath = gameDir.resolve(MANIFEST);
                       if (Files.exists(manifestPath)) {
                           GameManifest manifest = GameManifest.load(manifestPath);
                           manifests.add(manifest);
                           LOG.info("[GameSelector] - Found - Game '{}' at {}",
                               manifest.gameName(), gameDir.getFileName());
                       } else {
                           LOG.warn("[GameSelector] - Skipped - Directory '{}' has no {}.",
                               gameDir.getFileName(), MANIFEST);
                       }
                   });
        } catch (IOException e) {
            throw new StrataBootException(
                "[GameSelector] - Fatal - Failed to scan games directory: " + gamesDir, e);
        }

        if (manifests.isEmpty()) {
            throw new StrataBootException(
                "[GameSelector] - Fatal - No games found in: " + gamesDir.toAbsolutePath()
                + ". Install a game by placing a folder containing a game_manifest.json inside.");
        }

        LOG.info("[GameSelector] - Complete - Discovered {} game(s).", manifests.size());
        return Collections.unmodifiableList(manifests);
    }

    // ===============================================================
    // Selection
    // ===============================================================

    /**
     * Selects one {@link GameManifest} from the discovered list using CLI args
     * or auto-selection rules.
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
                .filter(m -> m.gameId().equalsIgnoreCase(requested))
                .findFirst()
                .orElseThrow(() -> new StrataBootException(
                    "[GameSelector] - Fatal - No game with id '" + requested + "' found. "
                    + "Available: " + available.stream().map(GameManifest::gameId).toList()));
        }

        if (available.size() == 1) {
            GameManifest selected = available.get(0);
            LOG.info("[GameSelector] - AutoSelected - Only one game installed: '{}'.",
                selected.gameName());
            return selected;
        }

        throw new StrataBootException(
            "[GameSelector] - Fatal - Multiple games installed but no --game argument provided. "
            + "Pass --game <id> to select one. Available: "
            + available.stream().map(GameManifest::gameId).toList());
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static String parseGameArg(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_GAME.equals(args[i])) return args[i + 1];
        }
        return null;
    }
}
