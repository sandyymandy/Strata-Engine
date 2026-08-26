package engine.strata.common.entity.anim;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// ===============================================================
// AnimationGraph
// ===============================================================

/**
 * An entity's whole animation logic, as data.
 *
 * <p>Immutable and shared: three hundred characters run one graph, and everything
 * that differs between them lives in a {@link GraphEvaluator}.
 *
 * <h2>The load-bearing property of this class is what it cannot see</h2>
 *
 * <p>A graph names clips by string and bones by string and holds nothing else.
 * {@code SimulationBoundaryTest} forbids {@code common} from naming
 * {@code engine.strata.client} at all, so a state machine that could reach a
 * keyframe would fail the build &mdash; which is exactly the enforcement wanted.
 * The graph is the contract both sides share; the keyframes behind those names are
 * the client's business alone.
 *
 * <p>Block models already have this shape for the same reason: the server needs
 * collision from a block model and the client needs its geometry, and neither
 * loads the other's half.
 *
 * @param version    the format version this was authored at.
 * @param parameters what gameplay may set, by name.
 * @param layers     the state machines, in evaluation order.
 */
public record AnimationGraph(
        int version,
        Map<String, Parameters.Declaration> parameters,
        List<GraphLayer> layers) {

    public AnimationGraph {
        parameters = Collections.unmodifiableMap(new LinkedHashMap<>(parameters));
        layers = List.copyOf(layers);
    }

    /** @return a fresh parameter set, at this graph's declared defaults. */
    public Parameters newParameters() {
        return new Parameters(parameters);
    }

    /**
     * @param name the layer name.
     * @return that layer, or {@code null} when this graph has none by that name.
     */
    public GraphLayer layer(String name) {
        for (GraphLayer layer : layers) {
            if (layer.name().equals(name)) {
                return layer;
            }
        }
        return null;
    }

    /**
     * Every distinct clip name any state in any layer plays.
     *
     * <p>What a client binds against, and what tells it at load rather than at the
     * first transition that a graph wants a clip the model does not ship.
     *
     * @return the clip names, in declaration order and without duplicates.
     */
    public List<String> clipNames() {
        Set<String> names = new LinkedHashSet<>();
        for (GraphLayer layer : layers) {
            for (GraphState state : layer.states().values()) {
                if (state.isBlended()) {
                    for (BlendSpace.Point point : state.blend().points()) {
                        names.add(point.clip());
                    }
                } else if (state.clip() != null) {
                    names.add(state.clip());
                }
            }
        }
        return List.copyOf(names);
    }
}
