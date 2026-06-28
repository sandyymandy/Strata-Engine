//==============================
// GameSelector
//==============================
package dev.strata.loader.instance;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.plugin.GameManifest;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

/*
 * Scans the instance /games directory for installed games and resolves which
 * one the engine should boot into.
 *
 * Each game lives in its own subdirectory containing a game_manifest.json:
 *
 *   .strataengine/
 *     games/
 *       my_awesome_game/
 *         game_manifest.json
 *       another_game/
 *         game_manifest.json
 *
 * Selection priority:
 *   1. CLI argument --game <game-folder-name> selects directly.
 *   2. If exactly one game is installed, it is selected automatically.
 *   3. Otherwise, a fatal error is thrown listing the available games
 *      (headless/launcher UI selection is handled by the caller).
 */
public final class GameSelector {

    private static final Logger LOG          = StrataLogger.get(GameSelector.class);
    private static final String ARG_GAME     = "--game";
    private static final String MANIFEST     = "game_manifest.json";

    private GameSelector() {}

    //==============================
    // Public API
    //==============================

    /*
     * Scans the games directory and returns all discovered GameManifests.
     * Throws StrataBootException if no games are found.
     */
    public static List<GameManifest> discoverAll(InstanceDirectory instance) {
        Path gamesDir = instance.games();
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
                           LOG.warn("[GameSelector] - Skipped - Directory '{}' has no {}",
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
                + ". Install a game by placing a folder with a game_manifest.json inside.");
        }

        LOG.info("[GameSelector] - Complete - Discovered {} game(s).", manifests.size());
        return Collections.unmodifiableList(manifests);
    }

    /*
     * Selects one GameManifest from the discovered list using CLI args or
     * auto-selection rules. Throws StrataBootException if selection is
     * ambiguous and no --game argument was provided.
     */
    public static GameManifest select(List<GameManifest> available, String[] args) {
        /* 1. Explicit CLI selection */
        String requested = parseGameArg(args);
        if (requested != null) {
            return available.stream()
                .filter(m -> m.gameId().equalsIgnoreCase(requested))
                .findFirst()
                .orElseThrow(() -> new StrataBootException(
                    "[GameSelector] - Fatal - No game with id '" + requested + "' found. "
                    + "Available: " + available.stream().map(GameManifest::gameId).toList()));
        }

        /* 2. Auto-select if only one game is installed */
        if (available.size() == 1) {
            GameManifest selected = available.get(0);
            LOG.info("[GameSelector] - AutoSelected - Only one game installed: '{}'",
                selected.gameName());
            return selected;
        }

        /* 3. Ambiguous — list options and fail fast */
        List<String> ids = available.stream().map(GameManifest::gameId).toList();
        throw new StrataBootException(
            "[GameSelector] - Fatal - Multiple games installed but no --game argument provided. "
            + "Pass --game <id> to select one. Available: " + ids);
    }

    //==============================
    // Helpers
    //==============================

    private static String parseGameArg(String[] args) {
        for (int i = 0; i < args.length - 1; i++) {
            if (ARG_GAME.equals(args[i])) return args[i + 1];
        }
        return null;
    }
}
