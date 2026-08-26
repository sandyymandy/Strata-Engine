package engine.strata.common.entity.anim;

// ===============================================================
// Condition
// ===============================================================

/**
 * One test over one parameter.
 *
 * <p>A transition carries a list of these and fires when every one of them
 * passes. Only conjunction is offered, and that is a deliberate limit rather than
 * an unfinished feature: a graph with arbitrary boolean algebra in it becomes a
 * program authored in JSON, which is a thing nobody can debug and every engine
 * that has allowed it regrets. "Sprinting and grounded and not attacking" covers
 * what transitions actually need; anything past it belongs in an extra parameter
 * that gameplay computes where it can be read and tested.
 *
 * @param parameter the parameter to test.
 * @param test      how to test it.
 * @param threshold the value to test against; ignored by the tests that do not
 *                  take one.
 */
public record Condition(String parameter, Test test, float threshold) {

    /**
     * The comparisons a condition may make.
     *
     * <p>Each names the parameter kind it applies to, so the loader can reject
     * "{@code grounded > 0.5}" at load rather than leaving it to behave oddly at
     * runtime.
     */
    public enum Test {

        /** A float strictly greater than the threshold. */
        GREATER(Parameters.Kind.FLOAT),

        /** A float strictly less than the threshold. */
        LESS(Parameters.Kind.FLOAT),

        /** A boolean that is true. */
        IS_TRUE(Parameters.Kind.BOOLEAN),

        /** A boolean that is false. */
        IS_FALSE(Parameters.Kind.BOOLEAN),

        /** A trigger that is raised. */
        TRIGGERED(Parameters.Kind.TRIGGER);

        private final Parameters.Kind kind;

        Test(Parameters.Kind kind) {
            this.kind = kind;
        }

        /** @return the parameter kind this test can be applied to. */
        public Parameters.Kind appliesTo() {
            return kind;
        }
    }

    /**
     * @param parameters the entity's current parameter values.
     * @return {@code true} when this test passes.
     */
    public boolean passes(Parameters parameters) {
        return switch (test) {
            case GREATER -> parameters.floatValue(parameter) > threshold;
            case LESS -> parameters.floatValue(parameter) < threshold;
            case IS_TRUE -> parameters.booleanValue(parameter);
            case IS_FALSE -> !parameters.booleanValue(parameter);
            case TRIGGERED -> parameters.isTriggered(parameter);
        };
    }

    /** @return {@code true} when this test consumes an edge if its transition fires. */
    public boolean consumesTrigger() {
        return test == Test.TRIGGERED;
    }
}
