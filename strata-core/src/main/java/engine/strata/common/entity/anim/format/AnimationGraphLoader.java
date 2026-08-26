package engine.strata.common.entity.anim.format;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataJson;
import engine.strata.api.data.DataList;
import engine.strata.api.data.DataType;
import engine.strata.api.data.schema.DataKind;
import engine.strata.api.data.schema.DataSchema;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.BlendSpace;
import engine.strata.common.entity.anim.Condition;
import engine.strata.common.entity.anim.GraphLayer;
import engine.strata.common.entity.anim.GraphState;
import engine.strata.common.entity.anim.LayerMask;
import engine.strata.common.entity.anim.Parameters;
import engine.strata.common.entity.anim.Transition;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// AnimationGraphLoader
// ===============================================================

/**
 * Reads a {@code .stranimgraph} into an {@link AnimationGraph}.
 *
 * <p>JSON, and deliberately: a graph is authored by hand and read by people, like
 * blockstates and unlike geometry. Nobody hand-edits a keyframe; everybody
 * hand-edits a transition threshold.
 *
 * <pre>
 * {
 *   "format_version": 1,
 *   "parameters": {
 *     "speed":    { "type": "float", "default": 0.0 },
 *     "grounded": { "type": "bool",  "default": true },
 *     "attack":   { "type": "trigger" }
 *   },
 *   "layers": [
 *     {
 *       "name": "base",
 *       "initial": "idle",
 *       "states": {
 *         "idle": { "clip": "idle", "loop": "loop", "derived": true },
 *         "walk": { "clip": "walk", "loop": "loop", "derived": true },
 *         "swing": { "clip": "attack", "loop": "once", "duration": 0.8 }
 *       },
 *       "transitions": [
 *         { "from": "*", "to": "swing", "when": [{"attack": "triggered"}],
 *           "crossfade": 0.1, "interrupt": true },
 *         { "from": "swing", "to": "idle", "exit_time": 1.0, "crossfade": 0.2 },
 *         { "from": "idle", "to": "walk", "when": [{"speed": "&gt; 0.1"}],
 *           "crossfade": 0.2 },
 *         { "from": "walk", "to": "idle", "when": [{"speed": "&lt; 0.1"}],
 *           "crossfade": 0.2 }
 *       ]
 *     }
 *   ]
 * }
 * </pre>
 *
 * <h2>Validated hard, at load</h2>
 *
 * <p>A transition naming a state that does not exist, a condition on a parameter
 * nobody declared, a layer with no initial state, a blend space whose points are
 * out of order &mdash; every one of these is silent at runtime. A transition to a
 * misspelled state simply never fires, and the report that comes back is "the
 * attack animation doesn't play sometimes", which is a day of looking in the wrong
 * place. So they are refusals here, with the file and the offending name in the
 * message.
 */
public final class AnimationGraphLoader {

    private static final Logger LOG = CoreLogger.get(AnimationGraphLoader.class);

    /** What a transition writes to mean "from whatever state you were in". */
    private static final String ANY_STATE = "*";

    /**
     * The shape of the file, declared once.
     *
     * <p>What a schema cannot judge is everything this format is actually about: whether
     * a transition names a state that exists, whether a condition tests a parameter
     * somebody declared, whether a blend space blends on a float. Those checks are the
     * bulk of this class and they stay in Java, which is the division the whole
     * data-driven foundation rests on - shape is data, meaning is code.
     */
    private static final DataSchema PARAMETER = DataSchema.of("parameter")
            .text("type", "float")
            .any("default")
            .build();

    private static final DataSchema POINT = DataSchema.of("blend point")
            .text("clip")
            .number("at", 0.0)
            .number("at_y", 0.0)
            .build();

    private static final DataSchema BLEND = DataSchema.of("blend space")
            .text("parameter")
            .optionalText("parameter_y")
            .list("points", POINT)
            .build();

    private static final DataSchema STATE = DataSchema.of("state")
            .optionalText("clip")
            .optionalObject("blend", BLEND)
            .text("loop", "loop")
            .number("speed", 1.0)
            .number("duration", 0.0)
            .flag("derived", false)
            .build();

    /**
     * A condition is an object of one entry, {@code {"speed": "> 0.1"}}, so its key is the
     * author's parameter name and no schema can name it. The empty schema says exactly
     * that: an object, with nothing this format fixes about it.
     */
    private static final DataSchema CONDITION = DataSchema.of("condition").build();

    private static final DataSchema TRANSITION = DataSchema.of("transition")
            .text("from", ANY_STATE)
            .text("to")
            .optionalList("when", CONDITION)
            .number("crossfade", 0.0)
            .number("exit_time", Transition.NO_EXIT_TIME)
            .flag("interrupt", false)
            .build();

    private static final DataSchema LAYER = DataSchema.of("layer")
            .text("name", "base")
            .text("initial")
            .number("weight", 1.0)
            .optionalList("mask", DataKind.TEXT)
            .flag("mask_descendants", true)
            .optionalMap("states", STATE)
            .optionalList("transitions", TRANSITION)
            .build();

    /** The shape of a graph file, declared once and used by the content type too. */
    public static final DataSchema SCHEMA = DataSchema.of("animation graph")
            .version(AssetVersion.ANIMATION_GRAPH)
            .optionalMap("parameters", PARAMETER)
            .list("layers", LAYER)
            .any("_comment")
            .build();

    private AnimationGraphLoader() {
    }

    // ===============================================================
    // Entry point
    // ===============================================================

    /**
     * Reads a graph from a stream, closing it.
     *
     * @param stream the file's bytes.
     * @param source the file's name or path, quoted in every message.
     * @return the parsed graph.
     * @throws AnimationGraphException if it is not a usable graph.
     */
    public static AnimationGraph read(InputStream stream, String source) {
        try {
            return read(SCHEMA.read(DataJson.parse(stream, source), source), source);
        } catch (DataFormatException notAGraph) {
            throw new AnimationGraphException(notAGraph.getMessage(), notAGraph);
        }
    }

    /**
     * Reads a graph from a file the content index has already found and validated.
     *
     * @param root   the validated file.
     * @param source the file's name, quoted in every message.
     * @return the parsed graph.
     * @throws AnimationGraphException if it is not a usable graph.
     */
    public static AnimationGraph read(DataContainer root, String source) {
        for (String key : SCHEMA.unknown(root)) {
            LOG.warn("\"{}\" declares \"{}\", which no version of this format reads",
                    source, key);
        }

        int version = root.getInt(DataSchema.VERSION_KEY,
                AssetVersion.ANIMATION_GRAPH.current());
        Map<String, Parameters.Declaration> parameters = readParameters(root, source);
        List<GraphLayer> layers = readLayers(root, parameters, source);

        AnimationGraph graph = new AnimationGraph(version, parameters, layers);
        LOG.debug("Read graph {}: {} parameter(s), {} layer(s), {} clip(s) referenced",
                source, parameters.size(), layers.size(), graph.clipNames().size());
        return graph;
    }

    // ===============================================================
    // Parameters
    // ===============================================================

    private static Map<String, Parameters.Declaration> readParameters(
            DataContainer root, String source) {

        Map<String, Parameters.Declaration> out = new LinkedHashMap<>();
        if (!root.contains("parameters")) {
            return out;
        }

        DataContainer declared = root.getCompound("parameters");
        for (String name : declared.keys()) {
            if (DataContainer.isReserved(name)) {
                continue;
            }
            DataContainer spec = declared.getCompound(name);
            String type = spec.getString("type");

            Parameters.Kind kind = switch (type) {
                case "float" -> Parameters.Kind.FLOAT;
                case "bool", "boolean" -> Parameters.Kind.BOOLEAN;
                case "trigger" -> Parameters.Kind.TRIGGER;
                default -> throw new AnimationGraphException("\"" + source + "\" declares"
                        + " parameter \"" + name + "\" as type \"" + type
                        + "\"; it must be float, bool or trigger");
            };

            out.put(name, new Parameters.Declaration(name, kind, initialValue(spec, kind)));
        }
        return out;
    }

    /**
     * A default is written as whatever the parameter is: {@code true} for a bool,
     * {@code 0.5} for a float. The schema calls it anything because it is, and the
     * declared type is what says how to read it.
     */
    private static float initialValue(DataContainer spec, Parameters.Kind kind) {
        if (!spec.contains("default")) {
            return 0.0f;
        }
        if (kind == Parameters.Kind.BOOLEAN) {
            return spec.getBoolean("default") ? 1.0f : 0.0f;
        }
        return (float) spec.getDouble("default");
    }

    // ===============================================================
    // Layers
    // ===============================================================

    private static List<GraphLayer> readLayers(
            DataContainer root, Map<String, Parameters.Declaration> parameters, String source) {

        DataList declared = root.getList("layers");
        if (declared.isEmpty()) {
            throw new AnimationGraphException("\"" + source + "\" has an empty \"layers\";"
                    + " a graph with no layers decides nothing");
        }

        List<GraphLayer> layers = new ArrayList<>();
        for (int i = 0; i < declared.size(); i++) {
            layers.add(readLayer(declared.getCompound(i), parameters, source));
        }
        return layers;
    }

    private static GraphLayer readLayer(
            DataContainer object, Map<String, Parameters.Declaration> parameters, String source) {

        String name = object.getString("name");
        String where = "\"" + source + "\" layer \"" + name + "\"";

        Map<String, GraphState> states = readStates(object, parameters, where);
        if (states.isEmpty()) {
            throw new AnimationGraphException(where + " has no states");
        }

        String initial = object.getString("initial");
        if (!states.containsKey(initial)) {
            throw new AnimationGraphException(where + " starts in \"" + initial
                    + "\", which is not one of its states: " + states.keySet());
        }

        List<Transition> transitions = readTransitions(object, states, parameters, where);

        return new GraphLayer(name, readMask(object), (float) object.getDouble("weight"),
                initial, states, transitions);
    }

    private static LayerMask readMask(DataContainer object) {
        if (!object.contains("mask")) {
            return LayerMask.ALL;
        }
        DataList declared = object.getList("mask");
        List<String> bones = new ArrayList<>(declared.size());
        for (int i = 0; i < declared.size(); i++) {
            bones.add(declared.getString(i));
        }
        return new LayerMask(bones, object.getBoolean("mask_descendants"));
    }

    // ===============================================================
    // States
    // ===============================================================

    private static Map<String, GraphState> readStates(
            DataContainer object, Map<String, Parameters.Declaration> parameters,
            String where) {

        Map<String, GraphState> states = new LinkedHashMap<>();
        if (!object.contains("states")) {
            return states;
        }

        DataContainer declared = object.getCompound("states");
        for (String name : declared.keys()) {
            if (DataContainer.isReserved(name)) {
                continue;
            }
            DataContainer spec = declared.getCompound(name);
            String stateWhere = where + " state \"" + name + "\"";

            boolean hasClip = spec.contains("clip");
            boolean hasBlend = spec.contains("blend");
            if (hasClip == hasBlend) {
                throw new AnimationGraphException(stateWhere + " must name exactly one of"
                        + " \"clip\" or \"blend\"");
            }

            BlendSpace blend = hasBlend
                    ? readBlendSpace(spec.getCompound("blend"), parameters, stateWhere)
                    : null;

            String loopText = spec.getString("loop");
            GraphState.LoopMode loop = switch (loopText) {
                case "once" -> GraphState.LoopMode.ONCE;
                case "loop" -> GraphState.LoopMode.LOOP;
                case "hold" -> GraphState.LoopMode.HOLD;
                default -> throw new AnimationGraphException(stateWhere + " has loop mode \""
                        + loopText + "\"; it must be once, loop or hold");
            };

            states.put(name, new GraphState(
                    name,
                    hasClip ? spec.getString("clip") : null,
                    blend,
                    loop,
                    (float) spec.getDouble("speed"),
                    (float) spec.getDouble("duration"),
                    spec.getBoolean("derived")));
        }
        return states;
    }

    private static BlendSpace readBlendSpace(
            DataContainer spec, Map<String, Parameters.Declaration> parameters, String where) {

        String parameterX = spec.getString("parameter");
        requireFloatParameter(parameters, parameterX, where);

        String parameterY = null;
        if (spec.contains("parameter_y")) {
            parameterY = spec.getString("parameter_y");
            requireFloatParameter(parameters, parameterY, where);
        }

        DataList declared = spec.getList("points");
        if (declared.isEmpty()) {
            throw new AnimationGraphException(where + " is a blend space with no points");
        }

        List<BlendSpace.Point> points = new ArrayList<>(declared.size());
        for (int i = 0; i < declared.size(); i++) {
            DataContainer point = declared.getCompound(i);
            points.add(new BlendSpace.Point(
                    point.getString("clip"),
                    (float) point.getDouble("at"),
                    (float) point.getDouble("at_y")));
        }

        /*
         * The one-dimensional weighting walks the points in order rather than searching,
         * so an unordered space would silently blend the wrong pair. Sorted here rather
         * than refused, because "list them in order" is a rule an author should not have
         * to keep and the fix is one line.
         */
        if (parameterY == null) {
            points.sort((a, b) -> Float.compare(a.x(), b.x()));
        }
        return new BlendSpace(parameterX, parameterY, points);
    }

    private static void requireFloatParameter(
            Map<String, Parameters.Declaration> parameters, String name, String where) {

        Parameters.Declaration declaration = parameters.get(name);
        if (declaration == null) {
            throw new AnimationGraphException(where + " blends on \"" + name
                    + "\", which is not a declared parameter");
        }
        if (declaration.kind() != Parameters.Kind.FLOAT) {
            throw new AnimationGraphException(where + " blends on \"" + name
                    + "\", which is a " + declaration.kind() + " rather than a float");
        }
    }

    // ===============================================================
    // Transitions
    // ===============================================================

    private static List<Transition> readTransitions(
            DataContainer object, Map<String, GraphState> states,
            Map<String, Parameters.Declaration> parameters, String where) {

        List<Transition> transitions = new ArrayList<>();
        if (!object.contains("transitions")) {
            return transitions;
        }

        DataList declared = object.getList("transitions");
        for (int i = 0; i < declared.size(); i++) {
            DataContainer spec = declared.getCompound(i);

            String from = spec.getString("from");
            String to = spec.getString("to");
            String transitionWhere = where + " transition " + from + " -> " + to;

            if (!ANY_STATE.equals(from) && !states.containsKey(from)) {
                throw new AnimationGraphException(transitionWhere + " leaves \"" + from
                        + "\", which is not a state of this layer: " + states.keySet());
            }
            if (!states.containsKey(to)) {
                throw new AnimationGraphException(transitionWhere + " enters \"" + to
                        + "\", which is not a state of this layer: " + states.keySet());
            }

            List<Condition> conditions =
                    readConditions(spec, parameters, transitionWhere);

            float exitTime = (float) spec.getDouble("exit_time");

            if (exitTime >= 0.0f && !ANY_STATE.equals(from)
                    && states.get(from).duration() <= 0.0f) {
                LOG.warn("{} has an exit time but \"{}\" declares no duration, so it will"
                        + " never fire; give the state a \"duration\"", transitionWhere, from);
            }

            transitions.add(new Transition(
                    ANY_STATE.equals(from) ? null : from,
                    to,
                    conditions,
                    (float) spec.getDouble("crossfade"),
                    exitTime,
                    spec.getBoolean("interrupt")));
        }
        return transitions;
    }

    /**
     * Reads a transition's conditions.
     *
     * <p>Each is an object of one entry, {@code {"speed": "> 0.1"}}, which reads
     * closer to the sentence an author has in their head than a three-field record
     * would. The operator forms are {@code "> n"}, {@code "< n"}, {@code "true"},
     * {@code "false"} and {@code "triggered"}.
     */
    private static List<Condition> readConditions(
            DataContainer spec, Map<String, Parameters.Declaration> parameters, String where) {

        List<Condition> conditions = new ArrayList<>();
        if (!spec.contains("when")) {
            return conditions;
        }

        DataList declared = spec.getList("when");
        for (int i = 0; i < declared.size(); i++) {
            DataContainer entry = declared.getCompound(i);
            for (String parameter : entry.keys()) {
                if (DataContainer.isReserved(parameter)) {
                    continue;
                }
                if (entry.typeOf(parameter) != DataType.STRING) {
                    throw new AnimationGraphException(where + " tests \"" + parameter
                            + "\" with something that is not a test; a test is written"
                            + " \"> n\", \"< n\", \"true\", \"false\" or \"triggered\"");
                }
                String test = entry.getString(parameter).trim();

                Parameters.Declaration declaration = parameters.get(parameter);
                if (declaration == null) {
                    throw new AnimationGraphException(where + " tests \"" + parameter
                            + "\", which is not a declared parameter; declared are "
                            + parameters.keySet());
                }

                Condition condition = parseCondition(parameter, test, where);
                if (condition.test().appliesTo() != declaration.kind()) {
                    throw new AnimationGraphException(where + " tests \"" + parameter
                            + "\" with \"" + test + "\", which applies to a "
                            + condition.test().appliesTo() + " but it is declared as a "
                            + declaration.kind());
                }
                conditions.add(condition);
            }
        }
        return conditions;
    }

    private static Condition parseCondition(String parameter, String test, String where) {
        if ("true".equals(test)) {
            return new Condition(parameter, Condition.Test.IS_TRUE, 0.0f);
        }
        if ("false".equals(test)) {
            return new Condition(parameter, Condition.Test.IS_FALSE, 0.0f);
        }
        if ("triggered".equals(test)) {
            return new Condition(parameter, Condition.Test.TRIGGERED, 0.0f);
        }
        if (test.startsWith(">") || test.startsWith("<")) {
            Condition.Test comparison = test.startsWith(">")
                    ? Condition.Test.GREATER
                    : Condition.Test.LESS;
            try {
                return new Condition(parameter, comparison,
                        Float.parseFloat(test.substring(1).trim()));
            } catch (NumberFormatException e) {
                throw new AnimationGraphException(where + " tests \"" + parameter
                        + "\" against \"" + test + "\", which is not a number", e);
            }
        }
        throw new AnimationGraphException(where + " tests \"" + parameter + "\" with \""
                + test + "\"; it must be \"> n\", \"< n\", \"true\", \"false\""
                + " or \"triggered\"");
    }
}
