package engine.strata.loader.plugin;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.*;

/**
 * Constructs and resolves the plugin dependency graph (Directed Acyclic Graph).
 *
 * <p>Resolution rules:
 * <ul>
 *   <li>If Plugin B depends on Plugin A, A is initialised first.</li>
 *   <li>Cyclic dependencies cause an immediate {@link StrataBootException}.</li>
 *   <li>Missing dependencies cause an immediate {@link StrataBootException}.</li>
 *   <li>A dependency whose installed version does not satisfy its declared
 *       {@link VersionRange} causes an immediate {@link StrataBootException}.</li>
 *   <li>Game-manifest-required plugins not found on disk cause an immediate {@link StrataBootException}.</li>
 * </ul>
 *
 * <p>The DAG is keyed internally on plugin id strings (the {@code toString()}
 * form of each plugin's {@link engine.strata.api.registry.Identifier}) for
 * O(1) lookups, even though dependencies now arrive as formal
 * {@link DependencyConstraint} objects rather than raw strings — the
 * constraint's {@code id().toString()} is used as the graph key.
 *
 * <p>Uses Kahn's algorithm for topological sort — {@code O(V + E)} — which
 * detects cycles and produces a stable load order in one pass.
 */
public final class PluginGraph {

    private static final Logger LOG = StrataLogger.get(PluginGraph.class);

    private final List<PluginContainer> ordered;

    private PluginGraph(List<PluginContainer> ordered) {
        this.ordered = Collections.unmodifiableList(ordered);
    }

    // ===============================================================
    // Resolution
    // ===============================================================

    /**
     * Builds and resolves the dependency graph, including formal version
     * validation of every declared {@link DependencyConstraint}.
     *
     * @param discovered     all plugins found on disk by {@link PluginScanner}.
     * @param requiredByGame plugin id strings the game manifest explicitly requires.
     * @return a fully resolved {@link PluginGraph}.
     * @throws StrataBootException on cyclic, missing, or version-incompatible dependencies.
     */
    public static PluginGraph resolve(List<PluginContainer> discovered,
                                     List<String> requiredByGame) {
        // Index by id string (namespace:path) for O(1) dependency lookups.
        Map<String, PluginContainer> byId = new LinkedHashMap<>();
        for (PluginContainer c : discovered) {
            String idStr = c.id().toString();
            if (byId.containsKey(idStr)) {
                throw new StrataBootException(
                    "[PluginGraph] - Fatal - Duplicate plugin id '" + idStr + "' detected.");
            }
            byId.put(idStr, c);
        }

        for (String req : requiredByGame) {
            if (!byId.containsKey(req)) {
                throw new StrataBootException(
                    "[PluginGraph] - Fatal - Game requires plugin '" + req
                    + "' but it was not found in the plugins directory.");
            }
        }

        // Validate every dependency exists AND satisfies its declared version range.
        for (PluginContainer c : discovered) {
            for (DependencyConstraint dep : c.meta().dependencies()) {
                String depIdStr = dep.id().toString();
                PluginContainer depPlugin = byId.get(depIdStr);

                if (depPlugin == null) {
                    throw new StrataBootException(
                        "[PluginGraph] - Fatal - Plugin '" + c.id()
                        + "' depends on '" + depIdStr + "', which is not installed.");
                }

                String installedVersion = depPlugin.meta().version();
                if (!dep.versionRange().isSatisfiedBy(installedVersion)) {
                    throw new StrataBootException(
                        "[PluginGraph] - Fatal - Plugin '" + c.id() + "' requires '" + depIdStr
                        + "' " + dep.versionRange() + " but installed version is '"
                        + installedVersion + "'.");
                }

                LOG.debug("[PluginGraph] - VersionOk - '{}' satisfies '{}' {}.",
                    installedVersion, depIdStr, dep.versionRange());
            }
        }

        // Kahn's algorithm — edge A→B means "A must come before B" (B depends on A).
        Map<String, Integer>      inDegree = new LinkedHashMap<>();
        Map<String, List<String>> outEdges = new LinkedHashMap<>();

        for (String id : byId.keySet()) {
            inDegree.put(id, 0);
            outEdges.put(id, new ArrayList<>());
        }
        for (PluginContainer c : discovered) {
            for (DependencyConstraint dep : c.meta().dependencies()) {
                String depIdStr = dep.id().toString();
                outEdges.get(depIdStr).add(c.id().toString());
                inDegree.merge(c.id().toString(), 1, Integer::sum);
            }
        }

        Queue<String>         queue  = new ArrayDeque<>();
        List<PluginContainer> result = new ArrayList<>();

        inDegree.entrySet().stream()
            .filter(e -> e.getValue() == 0)
            .map(Map.Entry::getKey)
            .forEach(queue::add);

        while (!queue.isEmpty()) {
            String id = queue.poll();
            result.add(byId.get(id));
            LOG.debug("[PluginGraph] - Resolved - {}", id);

            for (String successor : outEdges.get(id)) {
                if (inDegree.merge(successor, -1, Integer::sum) == 0) {
                    queue.add(successor);
                }
            }
        }

        if (result.size() != byId.size()) {
            Set<String> cycled = new LinkedHashSet<>(byId.keySet());
            result.forEach(c -> cycled.remove(c.id().toString()));
            throw new StrataBootException(
                "[PluginGraph] - Fatal - Cyclic dependency detected among plugins: " + cycled
                + ". Cannot determine a safe load order.");
        }

        LOG.info("[PluginGraph] - Complete - DAG resolved. Load order: {}",
            result.stream().map(c -> c.id().toString()).toList());
        return new PluginGraph(result);
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    /**
     * Returns the plugins in dependency-resolved (topological) order.
     * The first plugin in the list has no dependencies.
     *
     * @return an unmodifiable ordered list of {@link PluginContainer PluginContainers}.
     */
    public List<PluginContainer> topologicalOrder() { return ordered; }
}
