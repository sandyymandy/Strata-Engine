package engine.strata.client.render.entity.anim;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.RenderUtils;
import engine.strata.client.render.entity.model.EntityAsset;
import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.format.AnimationGraphLoader;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

// ===============================================================
// AnimationLibrary
// ===============================================================

/**
 * Everything animated about a model, found and bound once.
 *
 * <p>The one thing the render stage talks to. It owns the {@link ClipLibrary}
 * behind it and adds the graph on top: given a loaded model, it produces the
 * {@link GraphBinding} that model animates through, or nothing at all when the
 * model has no graph.
 *
 * <p>A graph is resolved from the model's identifier the way its clips and its
 * skin are, by exchanging one path segment:
 *
 * <pre>
 *   strata:models/entities/player  &rarr;  strata:animations/entities/player.stranimgraph
 * </pre>
 *
 * <p>Three files that find each other by name and none of which names the others.
 * A model welded to the name of a sibling cannot be renamed and can never have a
 * second of anything, which is why {@code .strentity} stopped naming its skin.
 */
public final class AnimationLibrary {

    private static final Logger LOG = CoreLogger.get(AnimationLibrary.class);

    private final ClipLibrary clips = new ClipLibrary();
    private final Map<Identifier, GraphBinding> bindings = new HashMap<>();

    /** Models already tried and failed, so a broken graph is one log line, not one a frame. */
    private final Map<Identifier, Boolean> failed = new HashMap<>();

    /**
     * The graph a model animates through, loading and binding it the first time.
     *
     * <p>A model with no graph file is not an error and is not retried. A crate has
     * no state machine, and a model that has clips but no graph is a model
     * something else is expected to drive directly.
     *
     * @param asset the loaded model.
     * @return its binding, or {@code null} when it has no graph.
     */
    public GraphBinding bindingFor(EntityAsset asset) {
        Identifier modelId = asset.modelId();

        GraphBinding cached = bindings.get(modelId);
        if (cached != null) {
            return cached;
        }
        if (failed.containsKey(modelId)) {
            return null;
        }

        Identifier file = graphFor(modelId);
        try {
            AnimationGraph graph;
            try (InputStream stream = RenderUtils.openAsset(file)) {
                if (stream == null) {
                    LOG.debug("No graph at {}; {} will not animate by itself", file, modelId);
                    failed.put(modelId, Boolean.TRUE);
                    return null;
                }
                graph = AnimationGraphLoader.read(stream, file.toString());
            }

            GraphBinding binding = GraphBinding.bind(graph,
                    clips.load(modelId, asset.model().skeleton()),
                    asset.model().skeleton(), file.toString());

            bindings.put(modelId, binding);
            LOG.info("Bound {} to graph {} ({} layer(s))",
                    modelId, file, graph.layers().size());
            return binding;

        } catch (Exception e) {
            /*
             * One line, once. A graph that will not load leaves the model at its bind
             * pose, which is far better than failing the client over an asset - and
             * retrying every frame would bury the line that says what is wrong.
             */
            failed.put(modelId, Boolean.TRUE);
            LOG.error("Graph for {} could not be loaded; it will not animate", modelId, e);
            return null;
        }
    }

    /** @return the clips behind this library, for anything driving one directly. */
    public ClipLibrary clips() {
        return clips;
    }

    /**
     * The graph identifier a model uses by default: its clips' path, with the
     * graph's own extension.
     *
     * @param modelId the model's identifier.
     * @return the graph file's identifier.
     */
    public static Identifier graphFor(Identifier modelId) {
        Identifier base = ClipLibrary.animationsFor(modelId);
        return Identifier.of(base.getNamespace(), base.getPath() + ".stranimgraph");
    }
}
