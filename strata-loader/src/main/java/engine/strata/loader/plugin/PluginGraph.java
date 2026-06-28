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
 *   <li>Game-manifest-required plugins not found on disk cause an immediate {@link StrataBootException}.</li>
 * </ul>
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
     * Builds and resolves the dependency graph.
     *
     * @param discovered     all plugins found on disk by {@link PluginScanner}.
     * @param requiredByGame plugin ids the game manifest explicitly requires.
     * @return a fully resolved {@link PluginGraph}.
     * @throws StrataBootException on cyclic or missing dependencies.
     */
    public static PluginGraph resolve(List<PluginContainer> discovered,
                                     List<String> requiredByGame) {
        Map<String, PluginContainer> byId = new LinkedHashMap<>();
        for (PluginContainer c : discovered) {
            if (byId.containsKey(c.meta().id())) {
                throw new StrataBootException(
                    "[PluginGraph] - Fatal - Duplicate plugin id '" + c.meta().id() + "' detected.");
            }
            byId.put(c.meta().id(), c);
        }

        for (String req : requiredByGame) {
            if (!byId.containsKey(req)) {
                throw new StrataBootException(
                    "[PluginGraph] - Fatal - Game requires plugin '" + req
                    + "' but it was not found in the plugins directory.");
            }
        }

        for (PluginContainer c : discovered) {
            for (String dep : c.meta().dependencies()) {
                if (!byId.containsKey(dep)) {
                    throw new StrataBootException(
                        "[PluginGraph] - Fatal - Plugin '" + c.meta().id()
                        + "' depends on '" + dep + "', which is not installed.");
                }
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
            for (String dep : c.meta().dependencies()) {
                outEdges.get(dep).add(c.meta().id());
                inDegree.merge(c.meta().id(), 1, Integer::sum);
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
            result.forEach(c -> cycled.remove(c.meta().id()));
            throw new StrataBootException(
                "[PluginGraph] - Fatal - Cyclic dependency detected among plugins: " + cycled
                + ". Cannot determine a safe load order.");
        }

        LOG.info("[PluginGraph] - Complete - DAG resolved. Load order: {}",
            result.stream().map(c -> c.meta().id()).toList());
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
