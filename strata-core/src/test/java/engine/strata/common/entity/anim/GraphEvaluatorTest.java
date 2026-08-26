package engine.strata.common.entity.anim;

import engine.strata.common.util.ServerTick;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// GraphEvaluatorTest
// ===============================================================

/**
 * A graph plus a parameter sequence produces a state sequence, which is
 * assertions on plain values.
 *
 * <p>No skeleton, no clips, no device, and that is not a convenience &mdash; it is
 * the boundary of §19 showing up as a property of the tests. Transition
 * conditions, exit times, interrupt rules and layer weights are all decidable from
 * numbers alone, and anything here that needed a keyframe would mean the state
 * machine had reached somewhere it must not.
 *
 * <p>Graphs are built from records rather than parsed from JSON, so that a bug in
 * the loader cannot fail these too.
 */
final class GraphEvaluatorTest {

    private static final float TOLERANCE = 0.0001f;

    /** How many ticks a second, which is what state timings are counted in. */
    private static final long HZ = (long) ServerTick.TICKS_PER_SECOND;

    // ===============================================================
    // Deciding
    // ===============================================================

    @Test
    void aGraphStartsInItsInitialState() {
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());
        assertEquals("idle", evaluator.stateOf(0));
    }

    @Test
    void aParameterCrossingAThresholdMovesTheState() {
        /*
         * The whole inversion. Nothing here says "play walk"; something says the entity
         * is moving at four blocks a second, and the graph draws the conclusion.
         */
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());

        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(1);

        assertEquals("walk", evaluator.stateOf(0));
    }

    @Test
    void aParameterFallingBackMovesItBack() {
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());

        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(1);

        /*
         * Past the crossfade before asking. A transition that does not declare itself
         * interrupting waits for the fade in progress, which is the next test.
         */
        evaluator.parameters().setFloat("speed", 0.0f);
        evaluator.tick(1 + HZ);

        assertEquals("idle", evaluator.stateOf(0));
    }

    @Test
    void aTransitionWaitsForTheCrossfadeAlreadyRunning() {
        /*
         * Standard, and worth stating rather than discovering. A state entered a
         * quarter of a second ago is still visibly arriving; letting the next
         * transition fire into the middle of that gives two fades overlapping on one
         * layer and a character that never finishes reaching any pose.
         *
         * The cost is that a state cannot change during a fade, so a fade is a
         * commitment. A transition that must be able to cut in says so with
         * "interrupt", which is what an attack does.
         */
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());

        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(1);
        assertTrue(evaluator.isCrossfading(0));

        evaluator.parameters().setFloat("speed", 0.0f);
        evaluator.tick(2);

        assertEquals("walk", evaluator.stateOf(0),
                "the fade into walk had not finished, so nothing may leave yet");
    }

    @Test
    void hysteresisKeepsAStateFromFlickeringAtItsThreshold() {
        /*
         * Different thresholds in each direction, which is why a graph is authored
         * rather than derived. A speed hovering on one number would otherwise change
         * state every tick, and the character would vibrate between two clips.
         */
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());

        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(1);
        assertEquals("walk", evaluator.stateOf(0));

        /* Between the two thresholds: too slow to start walking, too fast to stop. */
        evaluator.parameters().setFloat("speed", 0.5f);
        evaluator.tick(2);
        assertEquals("walk", evaluator.stateOf(0), "it should hold rather than flicker");
    }

    @Test
    void theFirstMatchingTransitionWins() {
        /*
         * Declaration order is priority order, which is how a graph says "an attack
         * beats a stumble" without a priority field nobody would keep consistent.
         */
        Map<String, GraphState> states = new LinkedHashMap<>();
        states.put("idle", state("idle", "idle"));
        states.put("first", state("first", "a"));
        states.put("second", state("second", "b"));

        AnimationGraph graph = graphOf(
                Map.of("go", declare("go", Parameters.Kind.BOOLEAN, 0.0f)),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "idle", states, List.of(
                        transition("idle", "first", List.of(is("go", true))),
                        transition("idle", "second", List.of(is("go", true))))));

        GraphEvaluator evaluator = new GraphEvaluator(graph);
        evaluator.parameters().setBoolean("go", true);
        evaluator.tick(1);

        assertEquals("first", evaluator.stateOf(0));
    }

    // ===============================================================
    // Triggers
    // ===============================================================

    @Test
    void aTriggerFiresOnceAndIsConsumed() {
        /*
         * The reason a trigger is not a boolean. Gameplay raises an edge and forgets
         * about it; a boolean would have to be lowered again, and whichever tick that
         * was forgotten the transition would fire a second time.
         */
        GraphEvaluator evaluator = new GraphEvaluator(withAttack());

        evaluator.parameters().trigger("attack");
        evaluator.tick(1);
        assertEquals("swing", evaluator.stateOf(0));

        evaluator.forceState(0, "idle", 1);
        evaluator.tick(2);
        assertEquals("idle", evaluator.stateOf(0), "one press must not drive two swings");
    }

    @Test
    void aTriggerNothingActedOnDoesNotWaitAround() {
        /*
         * An edge is stale by the next tick. A button press that found no transition to
         * drive must not fire one three seconds later when the entity happens to reach a
         * state that tests it.
         */
        GraphEvaluator evaluator = new GraphEvaluator(withAttack());

        evaluator.forceState(0, "swing", 0);
        evaluator.parameters().trigger("attack");
        evaluator.tick(1);

        assertFalse(evaluator.parameters().isTriggered("attack"),
                "the edge should have been dropped at the end of the tick");
    }

    @Test
    void aTransitionThatOnlyMatchedDoesNotEatTheEdge() {
        /*
         * A trigger is consumed by the transition that fires, not by every one that
         * tested it. A higher-priority transition blocked on its exit time must not
         * swallow the press that the next one down would have acted on.
         */
        Map<String, GraphState> states = new LinkedHashMap<>();
        states.put("idle", timedState("idle", "idle", 1.0f));
        states.put("blocked", state("blocked", "a"));
        states.put("open", state("open", "b"));

        AnimationGraph graph = graphOf(
                Map.of("go", declare("go", Parameters.Kind.TRIGGER, 0.0f)),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "idle", states, List.of(
                        new Transition("idle", "blocked", List.of(triggered("go")),
                                0.0f, 5.0f, false),
                        transition("idle", "open", List.of(triggered("go"))))));

        GraphEvaluator evaluator = new GraphEvaluator(graph);
        evaluator.parameters().trigger("go");
        evaluator.tick(1);

        assertEquals("open", evaluator.stateOf(0),
                "the blocked transition tested the trigger and must not have consumed it");
    }

    // ===============================================================
    // Exit times and interrupts
    // ===============================================================

    @Test
    void anExitTimeHoldsAStateUntilItHasRun() {
        AnimationGraph graph = graphOf(
                Map.of(),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "swing",
                        Map.of("swing", timedState("swing", "attack", 1.0f),
                                "idle", state("idle", "idle")),
                        List.of(new Transition("swing", "idle", List.of(),
                                0.0f, 1.0f, false))));

        GraphEvaluator evaluator = new GraphEvaluator(graph);

        evaluator.tick(HZ / 2);
        assertEquals("swing", evaluator.stateOf(0), "halfway through, it holds");

        evaluator.tick(HZ + 1);
        assertEquals("idle", evaluator.stateOf(0), "and past the end, it goes");
    }

    @Test
    void aStateThatDeclaresNoDurationNeverReachesAnExitTime() {
        /*
         * It cannot answer "how far through", so it is treated as never having got
         * there. A transition that fired immediately instead would look like a graph
         * bug rather than a missing field; the loader warns about the field.
         */
        AnimationGraph graph = graphOf(
                Map.of(),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "swing",
                        Map.of("swing", state("swing", "attack"),
                                "idle", state("idle", "idle")),
                        List.of(new Transition("swing", "idle", List.of(),
                                0.0f, 1.0f, false))));

        GraphEvaluator evaluator = new GraphEvaluator(graph);
        evaluator.tick(HZ * 10);

        assertEquals("swing", evaluator.stateOf(0));
    }

    @Test
    void aCrossfadeBlocksAnotherTransitionUnlessItMayInterrupt() {
        GraphEvaluator evaluator = new GraphEvaluator(interruptible());

        evaluator.parameters().setBoolean("polite", true);
        evaluator.tick(1);
        assertEquals("second", evaluator.stateOf(0));
        assertTrue(evaluator.isCrossfading(0));

        /* A polite transition waits for the fade; a rude one does not. */
        evaluator.parameters().setBoolean("polite", false);
        evaluator.parameters().setBoolean("third", true);
        evaluator.tick(2);
        assertEquals("second", evaluator.stateOf(0), "a non-interrupting transition waits");

        evaluator.parameters().setBoolean("rude", true);
        evaluator.tick(3);
        assertEquals("rushed", evaluator.stateOf(0), "an interrupting one does not");
    }

    // ===============================================================
    // Crossfading
    // ===============================================================

    @Test
    void aCrossfadeHandsWeightFromOneStateToTheOther() {
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());

        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(1);

        List<GraphEvaluator.Playback> atStart = evaluator.playback(0.0f);
        assertEquals(2, atStart.size(), "both states play while the fade runs");
        assertEquals(1.0f, weightOf(atStart, "idle"), 0.01f, "the outgoing one still holds it all");
        assertEquals(0.0f, weightOf(atStart, "walk"), 0.01f);

        /* Halfway through a quarter-second fade. */
        evaluator.tick(1 + HZ / 8);
        List<GraphEvaluator.Playback> midway = evaluator.playback(0.0f);
        assertEquals(0.5f, weightOf(midway, "walk"), 0.05f);
        assertEquals(0.5f, weightOf(midway, "idle"), 0.05f);

        evaluator.tick(1 + HZ);
        List<GraphEvaluator.Playback> after = evaluator.playback(0.0f);
        assertEquals(1, after.size(), "and once it is over, only one state plays");
        assertEquals(1.0f, weightOf(after, "walk"), TOLERANCE);
    }

    @Test
    void weightsWithinALayerAlwaysSumToTheLayerWeight() {
        /*
         * Anything else over- or under-poses while a fade runs, which reads as a
         * character growing or shrinking into a new animation.
         */
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());
        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(1);

        for (long tick = 1; tick < 1 + HZ; tick += 3) {
            evaluator.tick(tick);
            float total = 0.0f;
            for (GraphEvaluator.Playback entry : evaluator.playback(0.0f)) {
                total += entry.weight();
            }
            assertEquals(1.0f, total, 0.001f, "weights did not sum to one at tick " + tick);
        }
    }

    // ===============================================================
    // Time in a state
    // ===============================================================

    @Test
    void timeInAStateIsMeasuredFromWhenItWasEntered() {
        /*
         * An entry tick, not an elapsed counter. A client told (attack, since 1204)
         * computes exactly how far in it should be no matter when it joined or how late
         * the packet was; one told "started three ticks ago" is wrong by the trip.
         */
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());
        evaluator.forceState(0, "walk", 100);
        evaluator.tick(100 + HZ);

        GraphEvaluator.Playback walk = evaluator.playback(0.0f).get(0);
        assertEquals(1.0f, walk.seconds(), 0.02f, "one second of ticks is one second in");
    }

    @Test
    void aStateSpeedScalesHowFastItsTimeRuns() {
        Map<String, GraphState> states = Map.of("fast",
                new GraphState("fast", "walk", null, GraphState.LoopMode.LOOP, 2.0f, 0.0f, false));

        AnimationGraph graph = graphOf(Map.of(),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "fast", states, List.of()));

        GraphEvaluator evaluator = new GraphEvaluator(graph);
        evaluator.tick(HZ);

        assertEquals(2.0f, evaluator.playback(0.0f).get(0).seconds(), 0.02f,
                "a second at double speed is two seconds of clip");
    }

    @Test
    void aPartialTickAdvancesTimeSmoothlyBetweenTicks() {
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());
        evaluator.forceState(0, "walk", 0);
        evaluator.tick(10);

        float whole = evaluator.playback(0.0f).get(0).seconds();
        float half = evaluator.playback(0.5f).get(0).seconds();

        assertTrue(half > whole, "a partial tick moves the playhead on");
        assertEquals(ServerTick.toSeconds(0.5), half - whole, 0.0001,
                "by exactly half a tick");
    }

    @Test
    void tickingBackwardsChangesNothing() {
        /*
         * The estimated clock can be corrected, and a graph that re-evaluated on a
         * backwards step would take every exit-time transition a second time.
         */
        GraphEvaluator evaluator = new GraphEvaluator(locomotion());
        evaluator.parameters().setFloat("speed", 4.0f);
        evaluator.tick(100);

        long entered = evaluator.enteredTickOf(0);
        evaluator.tick(50);

        assertEquals(entered, evaluator.enteredTickOf(0));
        assertEquals(100, evaluator.now());
    }

    // ===============================================================
    // Layers
    // ===============================================================

    @Test
    void everyLayerIsEvaluatedAndReportedSeparately() {
        AnimationGraph graph = new AnimationGraph(1,
                Map.of("speed", declare("speed", Parameters.Kind.FLOAT, 0.0f)),
                List.of(
                        new GraphLayer("base", LayerMask.ALL, 1.0f, "idle",
                                Map.of("idle", state("idle", "idle")), List.of()),
                        new GraphLayer("upper", new LayerMask(List.of("torso"), true), 0.5f,
                                "wave", Map.of("wave", state("wave", "wave")), List.of())));

        GraphEvaluator evaluator = new GraphEvaluator(graph);
        evaluator.tick(1);

        List<GraphEvaluator.Playback> playing = evaluator.playback(0.0f);
        assertEquals(2, playing.size());
        assertEquals(0, playing.get(0).layer());
        assertEquals(1.0f, playing.get(0).weight(), TOLERANCE);
        assertEquals(1, playing.get(1).layer());
        assertEquals(0.5f, playing.get(1).weight(), TOLERANCE,
                "a layer's own weight scales everything it plays");
    }

    // ===============================================================
    // Fixtures
    // ===============================================================

    /** Idle and walk, with different thresholds in each direction. */
    private static AnimationGraph locomotion() {
        Map<String, GraphState> states = new LinkedHashMap<>();
        states.put("idle", state("idle", "idle"));
        states.put("walk", state("walk", "walk"));

        return graphOf(
                Map.of("speed", declare("speed", Parameters.Kind.FLOAT, 0.0f)),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "idle", states, List.of(
                        new Transition("idle", "walk",
                                List.of(new Condition("speed", Condition.Test.GREATER, 0.6f)),
                                0.25f, Transition.NO_EXIT_TIME, false),
                        new Transition("walk", "idle",
                                List.of(new Condition("speed", Condition.Test.LESS, 0.4f)),
                                0.25f, Transition.NO_EXIT_TIME, false))));
    }

    private static AnimationGraph withAttack() {
        Map<String, GraphState> states = new LinkedHashMap<>();
        states.put("idle", state("idle", "idle"));
        states.put("swing", timedState("swing", "attack", 0.8f));

        return graphOf(
                Map.of("attack", declare("attack", Parameters.Kind.TRIGGER, 0.0f)),
                new GraphLayer("base", LayerMask.ALL, 1.0f, "idle", states, List.of(
                        transition(null, "swing", List.of(triggered("attack"))))));
    }

    private static AnimationGraph interruptible() {
        Map<String, GraphState> states = new LinkedHashMap<>();
        states.put("first", state("first", "a"));
        states.put("second", state("second", "b"));
        states.put("third", state("third", "c"));
        states.put("rushed", state("rushed", "d"));

        Map<String, Parameters.Declaration> parameters = new LinkedHashMap<>();
        parameters.put("polite", declare("polite", Parameters.Kind.BOOLEAN, 0.0f));
        parameters.put("third", declare("third", Parameters.Kind.BOOLEAN, 0.0f));
        parameters.put("rude", declare("rude", Parameters.Kind.BOOLEAN, 0.0f));

        return graphOf(parameters,
                new GraphLayer("base", LayerMask.ALL, 1.0f, "first", states, List.of(
                        new Transition("first", "second", List.of(is("polite", true)),
                                1.0f, Transition.NO_EXIT_TIME, false),
                        new Transition("second", "third", List.of(is("third", true)),
                                0.5f, Transition.NO_EXIT_TIME, false),
                        new Transition("second", "rushed", List.of(is("rude", true)),
                                0.5f, Transition.NO_EXIT_TIME, true))));
    }

    private static AnimationGraph graphOf(
            Map<String, Parameters.Declaration> parameters, GraphLayer layer) {
        return new AnimationGraph(1, parameters, List.of(layer));
    }

    private static Parameters.Declaration declare(
            String name, Parameters.Kind kind, float initial) {
        return new Parameters.Declaration(name, kind, initial);
    }

    private static GraphState state(String name, String clip) {
        return new GraphState(name, clip, null, GraphState.LoopMode.LOOP, 1.0f, 0.0f, false);
    }

    private static GraphState timedState(String name, String clip, float duration) {
        return new GraphState(name, clip, null, GraphState.LoopMode.ONCE, 1.0f, duration, false);
    }

    private static Transition transition(String from, String to, List<Condition> conditions) {
        return new Transition(from, to, conditions, 0.0f, Transition.NO_EXIT_TIME, false);
    }

    private static Condition is(String parameter, boolean value) {
        return new Condition(parameter,
                value ? Condition.Test.IS_TRUE : Condition.Test.IS_FALSE, 0.0f);
    }

    private static Condition triggered(String parameter) {
        return new Condition(parameter, Condition.Test.TRIGGERED, 0.0f);
    }

    private static float weightOf(List<GraphEvaluator.Playback> playing, String state) {
        for (GraphEvaluator.Playback entry : playing) {
            if (entry.state().name().equals(state)) {
                return entry.weight();
            }
        }
        return 0.0f;
    }
}
