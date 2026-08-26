package engine.strata.common.entity.anim.format;

import engine.strata.common.entity.anim.AnimationGraph;
import engine.strata.common.entity.anim.Condition;
import engine.strata.common.entity.anim.GraphLayer;
import engine.strata.common.entity.anim.GraphState;
import engine.strata.common.entity.anim.Parameters;
import engine.strata.common.entity.anim.Transition;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// AnimationGraphLoaderTest
// ===============================================================

/**
 * Reading a {@code .stranimgraph}, and refusing one that would fail quietly.
 *
 * <p>The refusals are the interesting half. Every one of them describes a graph
 * that loads perfectly and then does nothing: a transition to a misspelled state
 * simply never fires, and what comes back a week later is "the attack animation
 * doesn't play sometimes", which is a day spent looking at the sampler. Catching
 * them at load turns a week into a message.
 */
final class AnimationGraphLoaderTest {

    private static final float TOLERANCE = 0.0001f;

    // ===============================================================
    // What it reads
    // ===============================================================

    @Test
    void readsAGraphWithEverythingInIt() {
        AnimationGraph graph = read("""
                {
                  "format_version": 1,
                  "parameters": {
                    "speed":    { "type": "float", "default": 1.5 },
                    "grounded": { "type": "bool",  "default": true },
                    "attack":   { "type": "trigger" }
                  },
                  "layers": [
                    {
                      "name": "base",
                      "initial": "idle",
                      "states": {
                        "idle":  { "clip": "idle", "loop": "loop", "derived": true },
                        "swing": { "clip": "attack", "loop": "once", "duration": 0.8,
                                   "speed": 1.25 }
                      },
                      "transitions": [
                        { "from": "*", "to": "swing", "when": [{"attack": "triggered"}],
                          "crossfade": 0.1, "interrupt": true },
                        { "from": "swing", "to": "idle", "exit_time": 1.0, "crossfade": 0.2 }
                      ]
                    }
                  ]
                }
                """);

        assertEquals(1, graph.version());
        assertEquals(3, graph.parameters().size());
        assertEquals(Parameters.Kind.TRIGGER, graph.parameters().get("attack").kind());
        assertEquals(1.5f, graph.parameters().get("speed").defaultValue(), TOLERANCE);
        assertEquals(1.0f, graph.parameters().get("grounded").defaultValue(), TOLERANCE);

        GraphLayer base = graph.layer("base");
        assertNotNull(base);
        assertEquals("idle", base.initial());
        assertTrue(base.mask().isEverything(), "a layer with no mask moves everything");

        GraphState swing = base.state("swing");
        assertEquals("attack", swing.clip());
        assertEquals(GraphState.LoopMode.ONCE, swing.loop());
        assertEquals(0.8f, swing.duration(), TOLERANCE);
        assertEquals(1.25f, swing.speed(), TOLERANCE);
        assertFalse(swing.derived());
        assertTrue(base.state("idle").derived());

        Transition interrupting = base.transitions().get(0);
        assertTrue(interrupting.isFromAnyState(), "\"*\" means from wherever you were");
        assertTrue(interrupting.interrupt());
        assertEquals(Condition.Test.TRIGGERED, interrupting.conditions().get(0).test());

        Transition byTime = base.transitions().get(1);
        assertEquals(1.0f, byTime.exitTime(), TOLERANCE);
        assertTrue(byTime.conditions().isEmpty(), "an exit-time transition needs no condition");
    }

    @Test
    void readsEveryComparisonForm() {
        AnimationGraph graph = read("""
                {
                  "parameters": {
                    "speed": { "type": "float" },
                    "grounded": { "type": "bool" },
                    "hit": { "type": "trigger" }
                  },
                  "layers": [{
                    "initial": "a",
                    "states": { "a": {"clip": "a"}, "b": {"clip": "b"} },
                    "transitions": [
                      { "from": "a", "to": "b", "when": [{"speed": "> 2"}] },
                      { "from": "a", "to": "b", "when": [{"speed": "< 1"}] },
                      { "from": "a", "to": "b", "when": [{"grounded": "true"}] },
                      { "from": "a", "to": "b", "when": [{"grounded": "false"}] },
                      { "from": "a", "to": "b", "when": [{"hit": "triggered"}] }
                    ]
                  }]
                }
                """);

        List<Transition> transitions = graph.layers().get(0).transitions();
        assertEquals(Condition.Test.GREATER, transitions.get(0).conditions().get(0).test());
        assertEquals(2.0f, transitions.get(0).conditions().get(0).threshold(), TOLERANCE);
        assertEquals(Condition.Test.LESS, transitions.get(1).conditions().get(0).test());
        assertEquals(Condition.Test.IS_TRUE, transitions.get(2).conditions().get(0).test());
        assertEquals(Condition.Test.IS_FALSE, transitions.get(3).conditions().get(0).test());
        assertEquals(Condition.Test.TRIGGERED, transitions.get(4).conditions().get(0).test());
    }

    @Test
    void readsALayerMask() {
        AnimationGraph graph = read("""
                {
                  "layers": [
                    { "name": "base", "initial": "a", "states": {"a": {"clip": "a"}} },
                    { "name": "upper", "initial": "b", "weight": 0.75,
                      "mask": ["torso", "armL", "armR"],
                      "states": {"b": {"clip": "b"}} }
                  ]
                }
                """);

        GraphLayer upper = graph.layer("upper");
        assertEquals(List.of("torso", "armL", "armR"), upper.mask().bones());
        assertTrue(upper.mask().includeDescendants(), "descendants come along unless refused");
        assertEquals(0.75f, upper.weight(), TOLERANCE);
    }

    @Test
    void readsABlendSpaceAndOrdersItsPoints() {
        /*
         * Sorted rather than refused. The one-dimensional weighting walks the points in
         * order instead of searching, so an unordered space would silently blend the
         * wrong pair - and "list them in ascending order" is a rule an author should
         * not have to keep when the fix is one line.
         */
        AnimationGraph graph = read("""
                {
                  "parameters": { "speed": { "type": "float" } },
                  "layers": [{
                    "initial": "move",
                    "states": {
                      "move": {
                        "blend": {
                          "parameter": "speed",
                          "points": [
                            { "at": 5.5, "clip": "run" },
                            { "at": 0.0, "clip": "idle" },
                            { "at": 2.0, "clip": "walk" }
                          ]
                        },
                        "loop": "loop"
                      }
                    }
                  }]
                }
                """);

        GraphState move = graph.layers().get(0).state("move");
        assertTrue(move.isBlended());
        assertNull(move.clip());
        assertEquals(List.of("idle", "walk", "run"),
                move.blend().points().stream().map(p -> p.clip()).toList());
    }

    @Test
    void everyClipNameTheGraphNeedsIsReportedIncludingBlendPoints() {
        AnimationGraph graph = read("""
                {
                  "parameters": { "speed": { "type": "float" } },
                  "layers": [{
                    "initial": "move",
                    "states": {
                      "move": { "blend": { "parameter": "speed", "points": [
                          { "at": 0, "clip": "idle" }, { "at": 4, "clip": "run" }] } },
                      "jump": { "clip": "jump" }
                    }
                  }]
                }
                """);

        assertEquals(List.of("idle", "run", "jump"), graph.clipNames());
    }

    // ===============================================================
    // What it refuses
    // ===============================================================

    @Test
    void refusesATransitionToAStateThatDoesNotExist() {
        AnimationGraphException thrown = assertThrows(AnimationGraphException.class,
                () -> read("""
                        {
                          "layers": [{
                            "initial": "a",
                            "states": { "a": {"clip": "a"} },
                            "transitions": [{ "from": "a", "to": "tpyo" }]
                          }]
                        }
                        """));

        assertTrue(thrown.getMessage().contains("tpyo"), thrown.getMessage());
    }

    @Test
    void refusesATransitionFromAStateThatDoesNotExist() {
        assertThrows(AnimationGraphException.class, () -> read("""
                {
                  "layers": [{
                    "initial": "a",
                    "states": { "a": {"clip": "a"} },
                    "transitions": [{ "from": "nowhere", "to": "a" }]
                  }]
                }
                """));
    }

    @Test
    void refusesAConditionOnAParameterNobodyDeclared() {
        AnimationGraphException thrown = assertThrows(AnimationGraphException.class,
                () -> read("""
                        {
                          "parameters": { "speed": { "type": "float" } },
                          "layers": [{
                            "initial": "a",
                            "states": { "a": {"clip": "a"}, "b": {"clip": "b"} },
                            "transitions": [
                              { "from": "a", "to": "b", "when": [{"spede": "> 1"}] }]
                          }]
                        }
                        """));

        assertTrue(thrown.getMessage().contains("spede"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("speed"),
                "and says what was declared: " + thrown.getMessage());
    }

    @Test
    void refusesAComparisonAgainstTheWrongParameterKind() {
        /*
         * "grounded > 0.5" is a real thing somebody writes, and it would behave oddly
         * rather than obviously: a boolean is stored as one or zero, so it would work
         * by accident until somebody changed the threshold.
         */
        AnimationGraphException thrown = assertThrows(AnimationGraphException.class,
                () -> read("""
                        {
                          "parameters": { "grounded": { "type": "bool" } },
                          "layers": [{
                            "initial": "a",
                            "states": { "a": {"clip": "a"}, "b": {"clip": "b"} },
                            "transitions": [
                              { "from": "a", "to": "b", "when": [{"grounded": "> 0.5"}] }]
                          }]
                        }
                        """));

        assertTrue(thrown.getMessage().contains("BOOLEAN"), thrown.getMessage());
    }

    @Test
    void refusesALayerThatDoesNotSayWhereItStarts() {
        assertThrows(AnimationGraphException.class, () -> read("""
                { "layers": [{ "states": { "a": {"clip": "a"} } }] }
                """));
    }

    @Test
    void refusesAnInitialStateThatIsNotAState() {
        AnimationGraphException thrown = assertThrows(AnimationGraphException.class,
                () -> read("""
                        { "layers": [{ "initial": "b", "states": { "a": {"clip": "a"} } }] }
                        """));

        assertTrue(thrown.getMessage().contains("\"b\""), thrown.getMessage());
    }

    @Test
    void refusesAStateThatNamesBothAClipAndABlendSpace() {
        assertThrows(AnimationGraphException.class, () -> read("""
                {
                  "parameters": { "speed": { "type": "float" } },
                  "layers": [{
                    "initial": "a",
                    "states": { "a": { "clip": "a",
                      "blend": { "parameter": "speed", "points": [{"at":0,"clip":"b"}] } } }
                  }]
                }
                """));
    }

    @Test
    void refusesAStateThatNamesNeither() {
        assertThrows(AnimationGraphException.class, () -> read("""
                { "layers": [{ "initial": "a", "states": { "a": { "loop": "loop" } } }] }
                """));
    }

    @Test
    void refusesABlendSpaceOnANonFloatParameter() {
        assertThrows(AnimationGraphException.class, () -> read("""
                {
                  "parameters": { "grounded": { "type": "bool" } },
                  "layers": [{
                    "initial": "a",
                    "states": { "a": { "blend": { "parameter": "grounded",
                        "points": [{"at":0,"clip":"b"}] } } }
                  }]
                }
                """));
    }

    @Test
    void refusesAGraphWithNoLayers() {
        assertThrows(AnimationGraphException.class, () -> read("{ \"layers\": [] }"));
        assertThrows(AnimationGraphException.class, () -> read("{ }"));
    }

    @Test
    void refusesAnUnknownParameterType() {
        assertThrows(AnimationGraphException.class, () -> read("""
                {
                  "parameters": { "x": { "type": "vector" } },
                  "layers": [{ "initial": "a", "states": { "a": {"clip": "a"} } }]
                }
                """));
    }

    @Test
    void refusesAnUnknownLoopMode() {
        assertThrows(AnimationGraphException.class, () -> read("""
                { "layers": [{ "initial": "a",
                    "states": { "a": {"clip": "a", "loop": "pingpong"} } }] }
                """));
    }

    @Test
    void refusesAVersionFromTheFuture() {
        AnimationGraphException thrown = assertThrows(AnimationGraphException.class,
                () -> read("""
                        { "format_version": 99,
                          "layers": [{ "initial": "a", "states": { "a": {"clip": "a"} } }] }
                        """));

        assertTrue(thrown.getMessage().contains("99"));
    }

    @Test
    void refusesSomethingThatIsNotJsonAtAll() {
        assertThrows(AnimationGraphException.class,
                () -> read("this is not a graph"));
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static AnimationGraph read(String json) {
        return AnimationGraphLoader.read(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)),
                "test.stranimgraph");
    }
}
