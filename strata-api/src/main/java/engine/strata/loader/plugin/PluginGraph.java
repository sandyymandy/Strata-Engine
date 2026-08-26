package engine.strata.loader.plugin;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Constructs and resolves the plugin dependency graph (Directed Acyclic Graph).
 *
 * <p>Resolution rules:
 * <ul>
 *   <li>If Plugin B depends on Plugin A, A is initialised first.</li>
 *   <li>Cyclic dependencies cause an immediate {@link StrataBootException}.</li>
 *   <li>What a missing or an unexpectedly present plugin costs is the
 *       {@link DependencyKind}'s to say: {@code depends} and {@code breaks} halt the
 *       boot, {@code recommends} and {@code conflicts} warn, {@code suggests} is noted
 *       and nothing more.</li>
 *   <li>Ordering follows only the kinds that mean "that one first". A soft ordering is
 *       dropped rather than allowed to close a cycle, so a preference can never turn a
 *       satisfiable installation into a boot failure.</li>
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
                    "Duplicate plugin id '" + idStr + "' detected.");
            }
            byId.put(idStr, c);
        }

        for (String req : requiredByGame) {
            if (!byId.containsKey(req)) {
                throw new StrataBootException(
                    "Game requires plugin '" + req
                    + "' but it was not found in the plugins directory.");
            }
        }

        for (PluginContainer c : discovered) {
            for (DependencyConstraint dep : c.meta().dependencies()) {
                check(c, dep, byId.get(dep.id().toString()));
            }
        }

        // Kahn's algorithm — edge A→B means "A must come before B" (B depends on A).
        Map<String, Integer>      inDegree = new LinkedHashMap<>();
        Map<String, List<String>> outEdges = new LinkedHashMap<>();

        for (String id : byId.keySet()) {
            inDegree.put(id, 0);
            outEdges.put(id, new ArrayList<>());
        }
        /*
         * Hard edges first, then soft ones, and a soft edge is dropped when it would
         * close a cycle. A recommendation is a preference about order; a dependency is a
         * requirement, and turning a working installation into a boot failure because a
         * preference disagreed with a requirement would be the wrong way round.
         */
        for (PluginContainer c : discovered) {
            for (DependencyConstraint dep : orderingEdges(c, byId, DependencyKind.DEPENDS)) {
                addEdge(outEdges, inDegree, dep.id().toString(), c.id().toString());
            }
        }
        for (PluginContainer c : discovered) {
            for (DependencyConstraint dep : orderingEdges(c, byId, DependencyKind.RECOMMENDS)) {
                String from = dep.id().toString();
                String to   = c.id().toString();
                if (reaches(outEdges, to, from)) {
                    LOG.debug("Soft order '{}' before '{}' dropped; the reverse is required.",
                        from, to);
                    continue;
                }
                addEdge(outEdges, inDegree, from, to);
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
            LOG.debug("Resolved {}", id);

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
                "Cyclic dependency detected among plugins: " + cycled
                + ". Cannot determine a safe load order.");
        }

        LOG.info("DAG resolved. Load order: {}",
            result.stream().map(c -> c.id().toString()).toList());
        return new PluginGraph(result);
    }

    // ===============================================================
    // Checking
    // ===============================================================

    /**
     * Judges one declaration against what is actually installed.
     *
     * <p>The four outcomes are the point of {@link DependencyKind}: something wanted and
     * absent, something wanted and out of range, something unwanted and present, and
     * everything else. What each of those costs - a halted boot, a warning, or a debug
     * line - is the kind's to say, not this method's.
     *
     * @param declaring the plugin whose descriptor made the declaration.
     * @param dep       the declaration.
     * @param installed the named plugin, or {@code null} if it is not installed.
     */
    private static void check(PluginContainer declaring, DependencyConstraint dep,
                              PluginContainer installed) {
        DependencyKind kind = dep.kind();
        String named = dep.id().toString();

        if (!kind.wanted()) {
            if (installed == null || !dep.accepts(installed.meta().version())) {
                return;
            }
            String message = "Plugin '" + declaring.id() + "' declares that '" + named
                + "' " + dep.versionRange() + " is incompatible with it, and version '"
                + installed.meta().version() + "' is installed.";
            if (kind.fatal()) {
                throw new StrataBootException(message
                    + " Remove one of the two; they cannot run together.");
            }
            LOG.warn("{} Expect trouble.", message);
            return;
        }

        if (installed == null) {
            if (kind.fatal()) {
                throw new StrataBootException(
                    "Plugin '" + declaring.id() + "' depends on '" + named
                    + "', which is not installed.");
            }
            if (kind == DependencyKind.RECOMMENDS) {
                LOG.warn("Plugin '{}' recommends '{}' {}, which is not installed.",
                    declaring.id(), named, dep.versionRange());
            } else {
                LOG.debug("Plugin '{}' suggests '{}' {}, which is not installed.",
                    declaring.id(), named, dep.versionRange());
            }
            return;
        }

        String version = installed.meta().version();
        if (dep.accepts(version)) {
            LOG.debug("VersionOk '{}' satisfies '{}' {}.", version, named, dep.versionRange());
            return;
        }
        if (kind.fatal()) {
            throw new StrataBootException(
                "Plugin '" + declaring.id() + "' requires '" + named
                + "' " + dep.versionRange() + " but installed version is '" + version + "'.");
        }
        LOG.warn("Plugin '{}' recommends '{}' {} but '{}' is installed.",
            declaring.id(), named, dep.versionRange(), version);
    }

    // ===============================================================
    // Edges
    // ===============================================================

    private static List<DependencyConstraint> orderingEdges(
            PluginContainer plugin, Map<String, PluginContainer> byId, DependencyKind kind) {
        List<DependencyConstraint> edges = new ArrayList<>();
        for (DependencyConstraint dep : plugin.meta().dependencies()) {
            if (dep.kind() == kind && byId.containsKey(dep.id().toString())) {
                edges.add(dep);
            }
        }
        return edges;
    }

    private static void addEdge(Map<String, List<String>> outEdges,
                                Map<String, Integer> inDegree, String from, String to) {
        outEdges.get(from).add(to);
        inDegree.merge(to, 1, Integer::sum);
    }

    /** @return {@code true} if {@code target} is already reachable from {@code start}. */
    private static boolean reaches(Map<String, List<String>> outEdges,
                                   String start, String target) {
        Deque<String> pending = new ArrayDeque<>(List.of(start));
        Set<String>   seen    = new LinkedHashSet<>();
        while (!pending.isEmpty()) {
            String id = pending.pop();
            if (id.equals(target)) {
                return true;
            }
            if (seen.add(id)) {
                pending.addAll(outEdges.getOrDefault(id, List.of()));
            }
        }
        return false;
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
