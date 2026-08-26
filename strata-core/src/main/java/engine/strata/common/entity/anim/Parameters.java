package engine.strata.common.entity.anim;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

// ===============================================================
// Parameters
// ===============================================================

/**
 * The values gameplay sets and the graph reads.
 *
 * <p>This is the whole inversion §8 rests on. Gameplay says {@code speed = 4.2}
 * and {@code grounded = false}; it never says "play the jump clip". That is what
 * lets the same graph run on the server and the client and reach the same answer,
 * and it is what stops a designer needing a programmer to retime a transition.
 *
 * <h2>Three kinds, and the third is not a boolean</h2>
 *
 * <p>A <b>float</b> and a <b>boolean</b> are levels: they are whatever they were
 * last set to, and reading one does not change it. A <b>trigger</b> is an edge —
 * "the attack button went down" — and is consumed by the first transition that
 * tests it, then cleared.
 *
 * <p>Modelling a trigger as a boolean is the tempting simplification and it fails
 * in a specific way: gameplay would have to set it true and then remember to set
 * it false, and whichever tick it forgot, the transition would fire again. A value
 * that clears itself when it is used cannot have that bug.
 *
 * <h2>Not thread-safe, deliberately</h2>
 *
 * <p>One of these belongs to one entity and is written and read on whichever
 * thread ticks it. Guarding it would mean a lock per parameter read per entity per
 * tick, to protect against sharing that is a bug on its own terms.
 */
public final class Parameters {

    /** What a parameter holds, and therefore how it behaves when it is read. */
    public enum Kind {

        /** A level, in whatever units gameplay chose. */
        FLOAT,

        /** A level that is true or false. */
        BOOLEAN,

        /** An edge, cleared by the first read that sees it. */
        TRIGGER
    }

    /**
     * One declared parameter.
     *
     * @param name         what a condition names it by.
     * @param kind         what it holds.
     * @param defaultValue the value it starts at; ignored for a trigger, which
     *                     starts unset because an edge that has already happened
     *                     before anything ran is not an edge.
     */
    public record Declaration(String name, Kind kind, float defaultValue) {
    }

    private final Map<String, Declaration> declared;
    private final Map<String, Float> values = new HashMap<>();
    private final Set<String> pendingTriggers = new HashSet<>();

    /**
     * @param declared what this graph declares, by name.
     */
    public Parameters(Map<String, Declaration> declared) {
        this.declared = Collections.unmodifiableMap(new LinkedHashMap<>(declared));
        reset();
    }

    /** Returns every parameter to the value it was declared with. */
    public void reset() {
        values.clear();
        pendingTriggers.clear();
        for (Declaration declaration : declared.values()) {
            if (declaration.kind() != Kind.TRIGGER) {
                values.put(declaration.name(), declaration.defaultValue());
            }
        }
    }

    // ===============================================================
    // Setting, which is gameplay's half
    // ===============================================================

    /**
     * Sets a float.
     *
     * <p>A name this graph does not declare is ignored rather than thrown. A graph
     * is data and the code that drives it is not: gameplay that sets {@code aiming}
     * on a cow's graph is asking a reasonable question of a graph that has no
     * opinion, and should not take the tick down for it.
     *
     * @param name  the parameter.
     * @param value its new value.
     */
    public void setFloat(String name, float value) {
        if (kindOf(name) == Kind.FLOAT) {
            values.put(name, value);
        }
    }

    /**
     * Sets a boolean.
     *
     * @param name  the parameter.
     * @param value its new value.
     */
    public void setBoolean(String name, boolean value) {
        if (kindOf(name) == Kind.BOOLEAN) {
            values.put(name, value ? 1.0f : 0.0f);
        }
    }

    /**
     * Raises a trigger, to be consumed by the first transition that tests it.
     *
     * @param name the parameter.
     */
    public void trigger(String name) {
        if (kindOf(name) == Kind.TRIGGER) {
            pendingTriggers.add(name);
        }
    }

    // ===============================================================
    // Reading, which is the graph's half
    // ===============================================================

    /**
     * @param name the parameter.
     * @return its value, or {@code 0} when this graph does not declare it.
     */
    public float floatValue(String name) {
        Float value = values.get(name);
        return value == null ? 0.0f : value;
    }

    /**
     * @param name the parameter.
     * @return its value, or {@code false} when this graph does not declare it.
     */
    public boolean booleanValue(String name) {
        return floatValue(name) != 0.0f;
    }

    /**
     * @param name the parameter.
     * @return {@code true} when this trigger is raised and has not been consumed.
     */
    public boolean isTriggered(String name) {
        return pendingTriggers.contains(name);
    }

    /**
     * Consumes a trigger, so that one press drives one transition.
     *
     * <p>Called by the evaluator when a transition it tested actually fires, never
     * when the condition merely passed. A transition that matched but lost to a
     * higher-priority one must not eat the edge that would have driven it.
     *
     * @param name the parameter.
     */
    public void consumeTrigger(String name) {
        pendingTriggers.remove(name);
    }

    /**
     * Drops every raised trigger.
     *
     * <p>An edge nothing acted on this tick is stale by the next one: a button
     * press that found no transition to drive should not fire one three seconds
     * later when the entity happens to reach a state that tests it.
     */
    public void clearTriggers() {
        pendingTriggers.clear();
    }

    // ===============================================================
    // Access
    // ===============================================================

    /**
     * @param name the parameter.
     * @return what it holds, or {@code null} when this graph does not declare it.
     */
    public Kind kindOf(String name) {
        Declaration declaration = declared.get(name);
        return declaration == null ? null : declaration.kind();
    }

    /** @return every declaration, by name. */
    public Map<String, Declaration> declarations() {
        return declared;
    }

    /**
     * @param name the parameter.
     * @return {@code true} when this graph declares it.
     */
    public boolean declares(String name) {
        return declared.containsKey(name);
    }
}
