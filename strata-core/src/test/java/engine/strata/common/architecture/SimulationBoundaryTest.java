package engine.strata.common.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

// ===============================================================
// SimulationBoundaryTest
// ===============================================================

/**
 * Fails when simulation code reaches for the renderer.
 *
 * <p>The simulation and the view are destined for separate modules, where Gradle will
 * enforce the boundary because one simply will not be on the other's compile path.
 * That enforcement arrives at the <em>end</em> of the split, which is the worst
 * possible time for it: the whole point of the boundary is to stop new couplings
 * being written, and by the time the modules exist every coupling that is going to
 * exist already does.
 *
 * <p>So the rule is enforced here first, while everything is still one module. This
 * costs a source scan and buys the ability to do the split incrementally, with the
 * build green the entire way, instead of as one enormous change in which nothing
 * compiles until it is finished.
 *
 * <h2>The allowlist shrinks, never grows</h2>
 *
 * <p>{@link #KNOWN_VIOLATIONS} records what was already coupled when this test was
 * written, so it could be introduced without first doing all the work it describes.
 * Two rules keep that from becoming a place where problems go to be forgotten:
 * a file not on the list may not violate, and a file <em>on</em> the list must
 * violate. The second is what matters &mdash; an entry that has been fixed fails the
 * test until it is removed, so the list cannot quietly outlive the problem.
 */
final class SimulationBoundaryTest {

    /**
     * Packages that must run on a headless server.
     *
     * <p>{@code world} is listed as a prefix rather than one entry per simulation
     * sub-package, so a new one is covered the moment it is created instead of the day
     * somebody remembers to add it here. It needed render sub-packages excluded from
     * it until they moved under {@code client}; now everything under {@code world}
     * simulates.
     */
    private static final List<String> SIMULATION_PACKAGES = List.of(
            "engine/helios/physics",
            "engine/strata/common/asset",
            "engine/strata/common/world",
            "engine/strata/common/network",
            "engine/strata/common/entity",
            "engine/strata/common/interaction",
            "engine/strata/common/item",
            "engine/strata/common/registries",
            "engine/strata/common/util",
            "engine/strata/server");

    /**
     * What simulation code may not name.
     *
     * <p>Matched against the whole file rather than its import list, because a
     * fully-qualified reference in a field declaration couples exactly as tightly as
     * an import and is exactly what someone reaches for when an import would look
     * wrong.
     *
     * <p>Three names, and it used to take nine. Six of them were render packages
     * sitting under {@code common} &mdash; each one needing an entry here <em>and</em>
     * an exclusion from the scan, so that scanning it would not report the renderer
     * for reaching at the renderer. Once they moved under {@code client} the single
     * prefix covered all of them and the exclusion list emptied out. A rule that needs
     * nine exceptions to state is a rule drawn in the wrong place.
     */
    private static final List<String> FORBIDDEN = List.of(
            "org.lwjgl",
            "engine.helios.rendering",
            "engine.strata.client");

    /**
     * Couplings that already existed when this test was written.
     *
     * <p>Empty, and that is the point: every entry was work scheduled for the
     * sim/view split, and the split has done it. A new one may only be added
     * alongside the plan for removing it.
     */
    private static final Set<String> KNOWN_VIOLATIONS = new LinkedHashSet<>(List.of());

    // ===============================================================
    // The Rule
    // ===============================================================

    @Test
    void simulationCodeDoesNotReachForTheRenderer() {
        List<String> unexpected = new ArrayList<>();
        Set<String> stillViolating = new LinkedHashSet<>();

        for (Path source : simulationSources()) {
            String relative = relativePath(source);
            List<String> found = forbiddenReferencesIn(source);
            if (found.isEmpty()) {
                continue;
            }
            if (KNOWN_VIOLATIONS.contains(relative)) {
                stillViolating.add(relative);
            } else {
                unexpected.add(relative + " -> " + String.join(", ", found));
            }
        }

        Set<String> fixed = new LinkedHashSet<>(KNOWN_VIOLATIONS);
        fixed.removeAll(stillViolating);

        if (!unexpected.isEmpty() || !fixed.isEmpty()) {
            StringBuilder message = new StringBuilder();
            if (!unexpected.isEmpty()) {
                message.append("Simulation code must not reference the renderer. New couplings:")
                        .append(System.lineSeparator());
                for (String violation : unexpected) {
                    message.append("  ").append(violation).append(System.lineSeparator());
                }
            }
            if (!fixed.isEmpty()) {
                message.append("These are listed as known violations but no longer violate. ")
                        .append("Remove them from KNOWN_VIOLATIONS:")
                        .append(System.lineSeparator());
                for (String stale : fixed) {
                    message.append("  ").append(stale).append(System.lineSeparator());
                }
            }
            fail(message.toString());
        }
    }

    @Test
    void theScanActuallyFindsSourceFiles() {
        /*
         * A path that resolves to nothing would make the rule above pass by examining
         * no files at all, which is the one way this test could fail silently.
         */
        assertTrue(simulationSources().size() > 50,
                "expected to scan the simulation packages, found " + simulationSources().size()
                        + " files under " + sourceRoot().toAbsolutePath());
    }

    // ===============================================================
    // Scanning
    // ===============================================================

    private static Path sourceRoot() {
        Path fromModule = Path.of("src", "main", "java");
        return Files.isDirectory(fromModule)
                ? fromModule
                : Path.of("strata-core", "src", "main", "java");
    }

    private static List<Path> simulationSources() {
        Path root = sourceRoot();
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(SimulationBoundaryTest::isSimulation)
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "Could not scan " + root.toAbsolutePath(), e);
        }
    }

    private static boolean isSimulation(Path path) {
        String normalised = relativePath(path);
        for (String simulation : SIMULATION_PACKAGES) {
            if (normalised.startsWith(simulation + "/")) {
                return true;
            }
        }
        return false;
    }

    private static String relativePath(Path path) {
        return sourceRoot().relativize(path).toString().replace('\\', '/');
    }

    private static List<String> forbiddenReferencesIn(Path source) {
        String text;
        try {
            text = Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + source, e);
        }

        String code = withoutComments(text);
        List<String> found = new ArrayList<>();
        for (String forbidden : FORBIDDEN) {
            if (code.contains(forbidden)) {
                found.add(forbidden);
            }
        }
        return found;
    }

    /**
     * Strips comments before matching.
     *
     * <p>Javadoc names render types constantly and legitimately &mdash; explaining
     * that the mesher drains a queue is documentation, not a dependency. Matching
     * against comments would make the rule impossible to satisfy without making the
     * code less well explained, which is the wrong trade.
     */
    private static String withoutComments(String text) {
        return text.replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("(?m)//.*$", "");
    }
}
