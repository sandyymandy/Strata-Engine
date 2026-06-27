package dev.strata.loader.plugin;

import dev.strata.loader.StrataBootException;
import dev.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.*;

/**
 * Constructs and resolves the plugin dependency graph (a Directed Acyclic
 * Graph / DAG) per the spec's loading pipeline.
 *
 * <p>Resolution rules:
 * <ul>
 *   <li>If Plugin B depends on Plugin A, A is initialised first.</li>
 *   <li>Cyclic dependencies cause an immediate fatal error.</li>
 *   <li>Missing dependencies cause an immediate fatal error.</li>
 *   <li>Plugins listed in the manifest's {@code required_plugins} that are
 *       not found on disk also cause a fatal error.</li>
 * </ul>
 *
 * <p>Implements Kahn's algorithm for topological sort so that both cycle
 * detection and ordering happen in a single O(V + E) pass.
 */
public final class PluginGraph {

    private static final Logger LOG = StrataLogger.get(PluginGraph.class);

    private final List<PluginContainer> ordered;

    private PluginGraph(List<PluginContainer> ordered) {
        this.ordered = Collections.unmodifiableList(ordered);
    }

    /**
     * Builds and resolves the graph.
     *
     * @param discovered     all plugins found on disk by {@link PluginScanner}.
     * @param requiredByGame plugin ids the game manifest explicitly requires.
     * @return a fully resolved graph.
     * @throws StrataBootException on cyclic or missing dependencies.
     */
    public static PluginGraph resolve(List<PluginContainer> discovered,
                                      List<String> requiredByGame) {
        // Index by id
        Map<String, PluginContainer> byId = new LinkedHashMap<>();
        for (PluginContainer c : discovered) {
            if (byId.containsKey(c.meta().id())) {
                throw new StrataBootException(
                        "Duplicate plugin id '" + c.meta().id() + "' detected. Aborting.");
            }
            byId.put(c.meta().id(), c);
        }

        // Validate that game-required plugins are present
        for (String req : requiredByGame) {
            if (!byId.containsKey(req)) {
                throw new StrataBootException(
                        "Game manifest requires plugin '" + req
                                + "' but it was not found in the plugins directory.");
            }
        }

        // Validate all dependency references exist
        for (PluginContainer c : discovered) {
            for (String dep : c.meta().dependencies()) {
                if (!byId.containsKey(dep)) {
                    throw new StrataBootException(
                            "Plugin '" + c.meta().id() + "' depends on '"
                                    + dep + "', which is not installed.");
                }
            }
        }

        // Kahn's algorithm — build in-degree map and adjacency list
        // Edge: A → B means "A must come before B" (B depends on A)
        Map<String, Integer> inDegree = new LinkedHashMap<>();
        Map<String, List<String>> outEdges = new LinkedHashMap<>();

        for (String id : byId.keySet()) {
            inDegree.put(id, 0);
            outEdges.put(id, new ArrayList<>());
        }
        for (PluginContainer c : discovered) {
            for (String dep : c.meta().dependencies()) {
                // dep → c  (dep must load before c)
                outEdges.get(dep).add(c.meta().id());
                inDegree.merge(c.meta().id(), 1, Integer::sum);
            }
        }

        // Start with nodes that have no dependencies
        Queue<String> queue = new ArrayDeque<>();
        for (Map.Entry<String, Integer> e : inDegree.entrySet()) {
            if (e.getValue() == 0) queue.add(e.getKey());
        }

        List<PluginContainer> result = new ArrayList<>();
        while (!queue.isEmpty()) {
            String id = queue.poll();
            result.add(byId.get(id));
            LOG.debug("[Graph] Resolved plugin: {}", id);

            for (String successor : outEdges.get(id)) {
                int newDeg = inDegree.merge(successor, -1, Integer::sum);
                if (newDeg == 0) queue.add(successor);
            }
        }

        // If we haven't processed every node there is a cycle
        if (result.size() != byId.size()) {
            Set<String> remaining = new LinkedHashSet<>(byId.keySet());
            result.forEach(c -> remaining.remove(c.meta().id()));
            throw new StrataBootException(
                    "Cyclic plugin dependency detected among: " + remaining
                            + ". Strata cannot resolve a safe load order.");
        }

        LOG.info("[Graph] DAG resolved successfully. Load order: {}",
                result.stream().map(c -> c.meta().id()).toList());
        return new PluginGraph(result);
    }

    /**
     * Returns the plugins in dependency-resolved (topological) order.
     * The first plugin in the list has no dependencies.
     */
    public List<PluginContainer> topologicalOrder() {
        return ordered;
    }
}
