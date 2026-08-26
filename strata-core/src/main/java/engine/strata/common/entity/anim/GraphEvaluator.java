package engine.strata.common.entity.anim;

import engine.strata.common.util.ServerTick;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// GraphEvaluator
// ===============================================================

/**
 * One entity's position in a graph.
 *
 * <p>The graph is shared and immutable; this is everything about one character
 * that is not. Per layer it holds the current state, the tick it was entered, and
 * whatever crossfade is still running out.
 *
 * <h2>Entry ticks, not elapsed counters</h2>
 *
 * <p>A state records <b>when it was entered</b> rather than how long it has been
 * running, and that is §9's decision arriving early. A client told
 * {@code (attack, since tick 1204)} computes exactly how far in it should be, no
 * matter when it joined or how late the packet was; a client told "attack started
 * three ticks ago" is wrong by however long the packet took and stays wrong. The
 * same value serves both, so there is one mechanism rather than two that can
 * disagree.
 *
 * <p>It is also why the shared tick was built first. Everything here is arithmetic
 * over a tick number.
 *
 * <h2>What this is not</h2>
 *
 * <p>It does not know what a clip is. It produces state names, times and weights;
 * turning those into keyframes belongs to the client, on the other side of a
 * boundary the build enforces.
 */
public final class GraphEvaluator {

    /**
     * One thing to play on one layer.
     *
     * <p>A layer produces one of these normally and two while crossfading &mdash;
     * the incoming state at a rising weight and the outgoing one at a falling
     * weight, summing to the layer's own weight.
     *
     * @param layer     which layer this belongs to, indexed as the graph declares.
     * @param state     the state to play.
     * @param seconds   how far into that state, already scaled by its speed.
     * @param weight    how strongly to mix it in.
     */
    public record Playback(int layer, GraphState state, float seconds, float weight) {
    }

    /** One layer's live position: where it is, and what it is still fading out of. */
    private static final class LayerCursor {

        private String state;
        private long enteredTick;

        private String fadingFrom;
        private long fadingEnteredTick;
        private float crossfadeSeconds;
        private long crossfadeStartTick;

        private boolean isCrossfading() {
            return fadingFrom != null;
        }
    }

    private final AnimationGraph graph;
    private final Parameters parameters;
    private final LayerCursor[] cursors;

    private long now;

    /**
     * @param graph the graph to evaluate.
     */
    public GraphEvaluator(AnimationGraph graph) {
        this.graph = graph;
        this.parameters = graph.newParameters();
        this.cursors = new LayerCursor[graph.layers().size()];
        for (int i = 0; i < cursors.length; i++) {
            cursors[i] = new LayerCursor();
        }
        reset(0L);
    }

    /**
     * Puts every layer back in its initial state as of a given tick.
     *
     * @param tick the tick to treat as the moment of entry.
     */
    public void reset(long tick) {
        this.now = tick;
        for (int i = 0; i < cursors.length; i++) {
            LayerCursor cursor = cursors[i];
            cursor.state = graph.layers().get(i).initial();
            cursor.enteredTick = tick;
            cursor.fadingFrom = null;
        }
        parameters.reset();
    }

    // ===============================================================
    // Stepping
    // ===============================================================

    /**
     * Advances to a tick and takes whatever transitions are now due.
     *
     * <p>Idempotent for a tick already reached, so a caller that ticks twice in one
     * server tick does not double-advance anything. Time only moves forward here;
     * a clock that jumped backwards would otherwise take every exit-time transition
     * a second time.
     *
     * @param tick the current tick, from {@link ServerTick}.
     */
    public void tick(long tick) {
        if (tick <= now) {
            return;
        }
        this.now = tick;

        for (int i = 0; i < cursors.length; i++) {
            evaluateLayer(i);
        }

        /*
         * An edge nothing acted on this tick is stale by the next: a button press that
         * found no transition to drive should not fire one three seconds later when the
         * entity happens to reach a state that tests it.
         */
        parameters.clearTriggers();
    }

    private void evaluateLayer(int index) {
        GraphLayer layer = graph.layers().get(index);
        LayerCursor cursor = cursors[index];

        if (cursor.isCrossfading() && crossfadeProgress(cursor) >= 1.0f) {
            cursor.fadingFrom = null;
        }

        GraphState current = layer.state(cursor.state);
        if (current == null) {
            return;
        }
        float progress = progressThrough(current, cursor.enteredTick);

        for (Transition transition : layer.transitions()) {
            if (!transition.leaves(cursor.state)) {
                continue;
            }
            if (cursor.isCrossfading() && !transition.interrupt()) {
                continue;
            }
            if (!transition.exitTimeReached(progress)) {
                continue;
            }
            if (!transition.conditionsPass(parameters)) {
                continue;
            }
            /*
             * A transition that merely matched must not eat the edge that drove it -
             * only the one that actually fires does, which is why this is here and not
             * inside the condition test.
             */
            for (Condition condition : transition.conditions()) {
                if (condition.consumesTrigger()) {
                    parameters.consumeTrigger(condition.parameter());
                }
            }
            enter(cursor, transition);
            return;
        }
    }

    private void enter(LayerCursor cursor, Transition transition) {
        if (transition.crossfade() > 0.0f) {
            cursor.fadingFrom = cursor.state;
            cursor.fadingEnteredTick = cursor.enteredTick;
            cursor.crossfadeSeconds = transition.crossfade();
            cursor.crossfadeStartTick = now;
        } else {
            cursor.fadingFrom = null;
        }
        cursor.state = transition.to();
        cursor.enteredTick = now;
    }

    // ===============================================================
    // Reading the result
    // ===============================================================

    /**
     * What every layer is playing, at what weight.
     *
     * <p>The output the client turns into clips. Weights within one layer sum to
     * that layer's weight, so a crossfade neither over- nor under-poses while it
     * runs.
     *
     * @param partialTick how far into the current tick, in {@code [0,1)}, so that a
     *                    clip advances smoothly between ticks rather than stepping.
     * @return one entry per playing state; two for a layer mid-crossfade.
     */
    public List<Playback> playback(float partialTick) {
        List<Playback> out = new ArrayList<>(cursors.length + 1);

        for (int i = 0; i < cursors.length; i++) {
            GraphLayer layer = graph.layers().get(i);
            LayerCursor cursor = cursors[i];

            GraphState current = layer.state(cursor.state);
            if (current == null) {
                continue;
            }

            float blend = cursor.isCrossfading() ? crossfadeProgress(cursor) : 1.0f;

            if (cursor.isCrossfading()) {
                GraphState previous = layer.state(cursor.fadingFrom);
                if (previous != null) {
                    out.add(new Playback(i, previous,
                            secondsIn(previous, cursor.fadingEnteredTick, partialTick),
                            layer.weight() * (1.0f - blend)));
                }
            }
            out.add(new Playback(i, current,
                    secondsIn(current, cursor.enteredTick, partialTick),
                    layer.weight() * blend));
        }
        return out;
    }

    /**
     * How far into a state's own timeline the playhead sits.
     *
     * <p>Scaled by the state's speed multiplier here rather than by whoever plays
     * it, so that "how far in" means the same thing to the exit-time check and to
     * the clip &mdash; a state running at half speed must reach its exit time at
     * half the rate, or a designer's timing would depend on which of the two was
     * asked.
     */
    private float secondsIn(GraphState state, long entered, float partialTick) {
        double ticks = (now - entered) + partialTick;
        return (float) (ServerTick.toSeconds(ticks) * state.speed());
    }

    /** How far through a state, as a fraction of its declared duration. */
    private float progressThrough(GraphState state, long entered) {
        if (state.duration() <= 0.0f) {
            /*
             * A state with no declared duration cannot answer "how far through" and is
             * treated as never having got there, so an exit-time transition off a looping
             * state that forgot to declare one simply does not fire. The loader warns; a
             * transition that fired immediately instead would look like a graph bug.
             */
            return 0.0f;
        }
        return secondsIn(state, entered, 0.0f) / state.duration();
    }

    private float crossfadeProgress(LayerCursor cursor) {
        if (cursor.crossfadeSeconds <= 0.0f) {
            return 1.0f;
        }
        double elapsed = ServerTick.toSeconds(now - cursor.crossfadeStartTick);
        return (float) Math.min(1.0, elapsed / cursor.crossfadeSeconds);
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the parameters gameplay sets on this entity. */
    public Parameters parameters() {
        return parameters;
    }

    /** @return the graph being evaluated. */
    public AnimationGraph graph() {
        return graph;
    }

    /** @return the tick this evaluator has reached. */
    public long now() {
        return now;
    }

    /**
     * @param layer the layer index.
     * @return the state that layer is in.
     */
    public String stateOf(int layer) {
        return cursors[layer].state;
    }

    /**
     * @param layer the layer index.
     * @return the tick that layer entered its current state.
     */
    public long enteredTickOf(int layer) {
        return cursors[layer].enteredTick;
    }

    /**
     * @param layer the layer index.
     * @return {@code true} while that layer is still fading out of its last state.
     */
    public boolean isCrossfading(int layer) {
        return cursors[layer].isCrossfading();
    }

    /**
     * Places a layer in a state directly, as §9's replication will.
     *
     * <p>Not for gameplay, which sets parameters and lets the graph decide. This is
     * for a client being told what the server concluded, and for a test that wants
     * to start partway through something.
     *
     * @param layer   the layer index.
     * @param state   the state to enter.
     * @param entered the tick it was entered on.
     */
    public void forceState(int layer, String state, long entered) {
        LayerCursor cursor = cursors[layer];
        cursor.state = state;
        cursor.enteredTick = entered;
        cursor.fadingFrom = null;
    }
}
