package engine.strata.api.data;

import engine.strata.api.registry.Identifier;
import engine.strata.api.version.Compatibility;
import engine.strata.api.version.FormatVersion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

// ===============================================================
// DataMigrations
// ===============================================================

/**
 * Upgrade steps that carry a {@link DataContainer} forward one revision at a time.
 *
 * <p>The alternative is a decoder that branches on the stored version at every field
 * it reads. That works for one revision and collapses at three: the branches
 * multiply, the current shape becomes impossible to see through the compatibility
 * code, and every new field has to be threaded back through every old path. A chain
 * of small steps keeps the decoder reading only the current shape, and confines each
 * historical change to the one function that knows about it.
 *
 * <pre>{@code
 * DataMigrations.register(MACHINE_FORMAT, 1, data -> data.renameKey("speed", "throughput"));
 * DataMigrations.register(MACHINE_FORMAT, 2, data -> data.putInt("tier", 1));
 * }</pre>
 *
 * <p>A step registered <em>from</em> version 1 produces version 2. Applying a
 * container stored at version 1 against a format now at version 3 therefore runs
 * both steps in order. The chain must be complete: a gap is refused at registration
 * time rather than discovered when a save that needs it fails to load.
 *
 * <h2>Steps must not lose what they do not understand</h2>
 *
 * <p>A step receives the whole container, including keys it knows nothing about, and
 * whatever it returns is what gets stored. Building a fresh container and copying
 * across the fields the step cares about will silently discard everything else,
 * including data belonging to addons that are not installed. Mutate and return, or
 * use {@link DataContainer#renameKey} and friends, which is why they exist.
 *
 * <p>Registration is expected during initialisation, before any world is opened.
 */
public final class DataMigrations {

    /** Format identifier to the steps registered for it, keyed by source revision. */
    private static final Map<Identifier, Map<Integer, UnaryOperator<DataContainer>>> STEPS =
            new LinkedHashMap<>();

    private DataMigrations() {
    }

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Registers the step that carries a container from one revision to the next.
     *
     * @param format      the format being migrated.
     * @param fromVersion the revision this step upgrades <em>from</em>; it produces
     *                    {@code fromVersion + 1}.
     * @param step        the upgrade, which must preserve keys it does not recognise.
     * @throws IllegalArgumentException if the revision is outside the format's
     *                                  readable range, or a step is already
     *                                  registered for it.
     */
    public static synchronized void register(FormatVersion format, int fromVersion,
                                             UnaryOperator<DataContainer> step) {
        if (step == null) {
            throw new IllegalArgumentException(
                    "A migration step must not be null");
        }
        if (fromVersion < format.oldestReadable() || fromVersion >= format.current()) {
            throw new IllegalArgumentException(
                    format.displayName() + " has no step from "
                    + fromVersion + "; it reads from " + format.oldestReadable() + " and writes "
                    + format.current() + ", so steps run from " + format.oldestReadable()
                    + " to " + (format.current() - 1));
        }

        Map<Integer, UnaryOperator<DataContainer>> forFormat =
                STEPS.computeIfAbsent(format.id(), id -> new LinkedHashMap<>());
        if (forFormat.putIfAbsent(fromVersion, step) != null) {
            throw new IllegalArgumentException(
                    format.displayName()
                    + " already has a step from version " + fromVersion);
        }
    }

    /**
     * Checks that a format's chain has no gaps.
     *
     * <p>Worth calling once after initialisation. A missing step is a defect that
     * otherwise stays invisible until someone opens a save old enough to need it,
     * which is exactly the moment it is least welcome.
     *
     * @param format the format to check.
     * @return the revisions with no registered step, in ascending order; empty when
     *         the chain is complete.
     */
    public static synchronized List<Integer> missingSteps(FormatVersion format) {
        Map<Integer, UnaryOperator<DataContainer>> forFormat =
                STEPS.getOrDefault(format.id(), Collections.emptyMap());

        List<Integer> missing = new ArrayList<>();
        for (int version = format.oldestReadable(); version < format.current(); version++) {
            if (!forFormat.containsKey(version)) {
                missing.add(version);
            }
        }
        return missing;
    }

    /**
     * @param format the format to inspect.
     * @return how many upgrade steps are registered for it.
     */
    public static synchronized int stepCount(FormatVersion format) {
        return STEPS.getOrDefault(format.id(), Collections.emptyMap()).size();
    }

    // ===============================================================
    // Application
    // ===============================================================

    /**
     * Carries a container forward to the format's current revision.
     *
     * @param format       the format being read.
     * @param foundVersion the revision the container was stored at.
     * @param stored       the container as read.
     * @return the upgraded container, or {@code stored} unchanged when it is already
     *         current.
     * @throws IllegalArgumentException if the revision cannot be read, or a step in
     *                                  the chain is missing.
     */
    public static DataContainer upgrade(FormatVersion format, int foundVersion,
                                        DataContainer stored) {
        Compatibility verdict = format.check(foundVersion);
        if (verdict == Compatibility.CURRENT) {
            return stored;
        }
        if (!verdict.isReadable()) {
            throw new IllegalArgumentException(format.describeFailure(foundVersion, verdict));
        }

        Map<Integer, UnaryOperator<DataContainer>> forFormat;
        synchronized (DataMigrations.class) {
            forFormat = new LinkedHashMap<>(
                    STEPS.getOrDefault(format.id(), Collections.emptyMap()));
        }

        DataContainer upgraded = stored;
        for (int version = foundVersion; version < format.current(); version++) {
            UnaryOperator<DataContainer> step = forFormat.get(version);
            if (step == null) {
                throw new IllegalArgumentException(
                        format.displayName() + " claims to read "
                        + "from version " + format.oldestReadable() + " but has no step from "
                        + version + "; the chain is incomplete");
            }
            upgraded = step.apply(upgraded);
            if (upgraded == null) {
                throw new IllegalArgumentException(
                        "The " + format.displayName() + " step from "
                        + version + " returned null; a step must return the container to store");
            }
        }
        return upgraded;
    }

    /**
     * Discards every registered step.
     *
     * <p>For tests, which register against throwaway formats in one JVM. Never call
     * it from engine code: a save part-way through loading would lose the chain it
     * depends on.
     */
    public static synchronized void clear() {
        STEPS.clear();
    }
}
