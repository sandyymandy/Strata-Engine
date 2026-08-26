package engine.strata.client.render.entity.anim;

import engine.strata.client.render.entity.model.BoneNode;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.BlendSpace;
import engine.strata.common.entity.anim.GraphLayer;
import engine.strata.common.entity.anim.GraphState;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// ===============================================================
// GraphBinding
// ===============================================================

/**
 * A graph, joined to one model's clips and one model's skeleton.
 *
 * <p>The graph names clips and bones by string because it lives in {@code common}
 * and cannot see either. This is where those names become things: a clip name
 * becomes an {@link AnimationClip}, a mask's bone names become a bitmap over
 * bone indices, and a state's declared duration is checked against the clip that
 * has to fill it.
 *
 * <p>Immutable and shared, like the graph and the clips behind it. Three hundred
 * characters wearing one model share one of these; only the
 * {@link GraphEvaluator} inside a {@link GraphPlayer} differs between them.
 *
 * <h2>Everything resolved once</h2>
 *
 * <p>Every lookup here is a map lookup or a tree walk, and every one of them would
 * otherwise happen per entity per frame. Resolving at bind is the same discipline
 * that put inverse bind matrices at bake and bone indices in a baked channel.
 */
public final class GraphBinding {

    private static final Logger LOG = CoreLogger.get(GraphBinding.class);

    /**
     * How far a state's declared duration may differ from its clip's before it is
     * worth saying so, in seconds.
     *
     * <p>A frame or so of slack, because a duration typed by hand into a graph is
     * not going to match a clip's length to the seventh decimal and a warning that
     * cried wolf would be turned off.
     */
    private static final float DURATION_SLACK = 0.05f;

    private final AnimationGraph graph;

    /** One resolved clip per graph clip name; absent when the model has no such clip. */
    private final Map<String, AnimationClip> clips;

    /** Per layer, which bones it may write, or {@code null} when it may write all. */
    private final boolean[][] masks;

    /** The widest blend space in the graph, so a player can size one scratch array. */
    private final int maxBlendPoints;

    private GraphBinding(AnimationGraph graph, Map<String, AnimationClip> clips,
                         boolean[][] masks, int maxBlendPoints) {
        this.graph = graph;
        this.clips = clips;
        this.masks = masks;
        this.maxBlendPoints = maxBlendPoints;
    }

    // ===============================================================
    // Binding
    // ===============================================================

    /**
     * Binds a graph to a model.
     *
     * <p>A clip a graph asks for and the model does not have is reported once and
     * left unresolved rather than refused: a graph is often shared between models
     * that differ in what they can do, and a creature with no attack clip should
     * idle rather than fail to load. A state whose clip is missing simply
     * contributes nothing.
     *
     * @param library  the model's clips, by name.
     * @param skeleton the model's skeleton, for resolving masks.
     * @param source   what to name in any message.
     * @return the binding.
     */
    public static GraphBinding bind(AnimationGraph graph, Map<String, AnimationClip> library,
                                    Skeleton skeleton, String source) {

        Map<String, AnimationClip> resolved = new HashMap<>();
        Set<String> missing = new LinkedHashSet<>();

        for (String name : graph.clipNames()) {
            AnimationClip clip = library.get(name);
            if (clip == null) {
                missing.add(name);
            } else {
                resolved.put(name, clip);
            }
        }
        if (!missing.isEmpty()) {
            LOG.warn("Graph {} names {} clip(s) this model does not have: {}",
                    source, missing.size(), String.join(", ", missing));
        }

        checkDurations(graph, resolved, source);

        boolean[][] masks = new boolean[graph.layers().size()][];
        int widest = 1;
        for (int i = 0; i < graph.layers().size(); i++) {
            GraphLayer layer = graph.layers().get(i);
            masks[i] = resolveMask(layer, skeleton, source);
            for (GraphState state : layer.states().values()) {
                if (state.isBlended()) {
                    widest = Math.max(widest, state.blend().points().size());
                }
            }
        }

        LOG.debug("Bound graph {}: {} clip(s), {} layer(s)",
                source, resolved.size(), graph.layers().size());
        return new GraphBinding(graph, Map.copyOf(resolved), masks, widest);
    }

    /**
     * Compares each state's authored duration against the clip behind it.
     *
     * <p>The check §8 asks for. The server needs to know how long a state lasts and
     * has no business parsing keyframes, so the graph carries the number; the
     * client is the only side that can tell whether it is true. A graph that has
     * drifted from its clips is a desync that would otherwise show up as an
     * animation ending at a different moment on each side, which is about the
     * hardest class of bug there is to attribute.
     *
     * <p>A warning rather than a refusal, because the number only matters to states
     * something actually waits on, and failing a whole model over a stale figure in
     * a state nothing exits by time would be worse than saying so.
     */
    private static void checkDurations(AnimationGraph graph,
                                       Map<String, AnimationClip> resolved, String source) {
        for (GraphLayer layer : graph.layers()) {
            for (GraphState state : layer.states().values()) {
                if (state.duration() <= 0.0f || state.isBlended()) {
                    continue;
                }
                AnimationClip clip = resolved.get(state.clip());
                if (clip == null) {
                    continue;
                }
                float actual = clip.duration() / Math.max(state.speed(), 1.0e-4f);
                if (Math.abs(actual - state.duration()) > DURATION_SLACK) {
                    LOG.warn("Graph {} says state '{}' lasts {}s, but clip '{}' at speed {}"
                                    + " runs {}s; the graph and its clips have drifted apart",
                            source, state.name(), state.duration(), clip.name(),
                            state.speed(), actual);
                }
            }
        }
    }

    /**
     * Turns a mask's bone names into a bitmap over bone indices.
     *
     * <p>Descendants come along by default, and this is where that is cheap: the
     * skeleton lists parents before children, so one forward pass settles every
     * bone. Masking {@code armL} without the forearm and hand beneath it gives a
     * shoulder that moves and an arm that does not, which is never what anybody
     * meant.
     */
    private static boolean[] resolveMask(GraphLayer layer, Skeleton skeleton, String source) {
        if (layer.mask().isEverything()) {
            return null;
        }

        List<String> named = layer.mask().bones();
        boolean[] allowed = new boolean[skeleton.size()];
        Set<String> unmatched = new LinkedHashSet<>(named);

        for (int i = 0; i < skeleton.size(); i++) {
            BoneNode bone = skeleton.bone(i);
            if (named.contains(bone.name())) {
                allowed[i] = true;
                unmatched.remove(bone.name());
            } else if (layer.mask().includeDescendants()
                    && bone.parentIndex() >= 0 && allowed[bone.parentIndex()]) {
                allowed[i] = true;
            }
        }

        if (!unmatched.isEmpty()) {
            LOG.warn("Graph {} layer '{}' masks bone(s) this model does not have: {}",
                    source, layer.name(), String.join(", ", unmatched));
        }
        return allowed;
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the graph this binds. */
    public AnimationGraph graph() {
        return graph;
    }

    /**
     * @param name the graph's name for a clip.
     * @return the baked clip, or {@code null} when the model does not have it.
     */
    public AnimationClip clip(String name) {
        return clips.get(name);
    }

    /**
     * @param layer the layer index.
     * @return which bones it may write, or {@code null} when it may write all.
     */
    public boolean[] mask(int layer) {
        return masks[layer];
    }

    /** @return the point count of the widest blend space, for sizing scratch. */
    public int maxBlendPoints() {
        return maxBlendPoints;
    }

    /**
     * The duration a blend space should be treated as having.
     *
     * <p>Weighted by the current mix, which is what keeps a walk and a run in step
     * while a character accelerates between them: each clip is sampled at the same
     * <em>fraction</em> of its own length rather than at the same absolute second,
     * so the feet land together instead of drifting in and out of phase.
     *
     * @param blend   the blend space.
     * @param weights one weight per point, as {@link BlendSpace#weigh} produced.
     * @return the reference duration, or {@code 0} when nothing resolved.
     */
    public float referenceDuration(BlendSpace blend, float[] weights) {
        float total = 0.0f;
        float weighted = 0.0f;
        List<BlendSpace.Point> points = blend.points();

        for (int i = 0; i < points.size(); i++) {
            if (weights[i] <= 0.0f) {
                continue;
            }
            AnimationClip clip = clips.get(points.get(i).clip());
            if (clip == null || clip.duration() <= 0.0f) {
                continue;
            }
            weighted += clip.duration() * weights[i];
            total += weights[i];
        }
        return total <= 0.0f ? 0.0f : weighted / total;
    }
}
