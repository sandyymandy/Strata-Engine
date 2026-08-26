package engine.strata.common.entity.anim;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// GraphLayer
// ===============================================================

/**
 * One state machine, and the bones it is allowed to move.
 *
 * <p>Layers are evaluated in declared order and each writes over the last, which is
 * why the base layer is declared first: an upper-body layer masked to the arms has
 * to arrive after the locomotion that moved them, or it would be the thing being
 * overwritten.
 *
 * @param name        what this layer is called, for messages and for a mask to be
 *                    described by.
 * @param mask        the bones it may move.
 * @param weight      how strongly it contributes, in {@code [0,1]}. One for a base
 *                    layer; less for something meant to tint rather than replace.
 * @param initial     the state it starts in.
 * @param states      every state, by name.
 * @param transitions every transition, <b>in priority order</b> &mdash; the first
 *                    whose conditions pass is the one that fires, so a graph says
 *                    "an attack beats a stumble" by declaring it first.
 */
public record GraphLayer(
        String name,
        LayerMask mask,
        float weight,
        String initial,
        Map<String, GraphState> states,
        List<Transition> transitions) {

    public GraphLayer {
        /*
         * Declaration order is preserved rather than copied into a hash map, because
         * it is meaningful: a state's position is its id, and replication sends that id
         * rather than the name. Map.copyOf has no defined iteration order and is salted
         * per JVM run, so it made the order differ between runs of the same build.
         */
        states = Collections.unmodifiableMap(new LinkedHashMap<>(states));
        transitions = List.copyOf(transitions);
    }

    /**
     * @return that state, or {@code null} when this layer has none by that name.
     */
    public GraphState state(String stateName) {
        return states.get(stateName);
    }
}
