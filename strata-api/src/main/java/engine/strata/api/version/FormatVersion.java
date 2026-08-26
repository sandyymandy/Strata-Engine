package engine.strata.api.version;

import engine.strata.api.registry.Identifier;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

// ===============================================================
// FormatVersion
// ===============================================================

/**
 * One stored binary structure, its current revision, and how far back this build can
 * read.
 *
 * <p>A counter, not a {@link Version}. A save format has no meaningful minor or
 * patch release &mdash; it changed or it did not &mdash; and giving it a
 * three-component version invites the mistake of gating a data read on the engine
 * version, which would break every world on every release. Formats move on their own
 * schedule and each carries its own number.
 *
 * <p>Every format an addon or the engine defines registers here at class
 * initialisation, which makes the set enumerable. That is what lets a world be
 * inspected before it is opened and reported on as a whole &mdash; "two formats in
 * this save are from a newer build" &mdash; rather than failing one structure at a
 * time, deep inside a decoder, with no way to say what else is wrong.
 *
 * <pre>{@code
 * public static final FormatVersion WORLD =
 *         FormatVersion.register(Identifier.ofEngine("world"), "world.strdat", 2, 1);
 * }</pre>
 *
 * <p>The registry is a static table of build constants rather than mutable runtime
 * state: entries are created by class initialisation and never change, so it carries
 * none of the reset-between-tests or two-instances-in-one-JVM problems that a
 * genuine service singleton would.
 */
public final class FormatVersion {

    private static final Map<Identifier, FormatVersion> REGISTERED = new LinkedHashMap<>();

    /**
     * Who owns the file a format describes, which decides what a mismatch means.
     *
     * <p>Both kinds answer the same question and share every comparison. What
     * differs is where the file lives, and therefore what can be done about a
     * version this build cannot read.
     */
    public enum Scope {

        /**
         * Part of a save. Recorded in a {@link VersionManifest} so a world can be
         * judged whole before it is opened, and a version outside range is a reason
         * to refuse to open it.
         */
        SAVE,

        /**
         * Part of the game archive: a model, a skin, a clip, a graph. Never written
         * by the engine and never recorded in a save &mdash; putting one in the
         * manifest would make a world unopenable because of a file that is not in
         * it. A version outside range is a reason to skip one asset and say so.
         */
        ASSET
    }

    private final Identifier id;
    private final String displayName;
    private final int current;
    private final int oldestReadable;
    private final Scope scope;

    private FormatVersion(Identifier id, String displayName,
                          int current, int oldestReadable, Scope scope) {
        this.id = id;
        this.displayName = displayName;
        this.current = current;
        this.oldestReadable = oldestReadable;
        this.scope = scope;
    }

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Declares a versioned format.
     *
     * @param id             names the format, and is what a version manifest records.
     * @param displayName    what to call it in a message, such as {@code "world.strdat"}.
     * @param current        the revision this build writes.
     * @param oldestReadable the oldest revision this build can upgrade from; equal to
     *                       {@code current} when there is no migration.
     * @return the format descriptor.
     * @throws IllegalArgumentException if the versions are inconsistent, or the
     *                                  identifier is already registered with a
     *                                  different definition.
     */
    public static synchronized FormatVersion register(Identifier id, String displayName,
                                                      int current, int oldestReadable) {
        return register(id, displayName, current, oldestReadable, Scope.SAVE);
    }

    /**
     * Declares a versioned format, saying who owns the file it describes.
     *
     * @param id             names the format, and is what a version manifest records.
     * @param displayName    what to call it in a message, such as {@code "world.strdat"}.
     * @param current        the revision this build writes.
     * @param oldestReadable the oldest revision this build can read; equal to
     *                       {@code current} when there is nothing older to read.
     * @param scope          whether this lives in a save or in the game archive.
     * @return the format descriptor.
     * @throws IllegalArgumentException if the versions are inconsistent, or the
     *                                  identifier is already registered with a
     *                                  different definition.
     */
    public static synchronized FormatVersion register(Identifier id, String displayName,
                                                      int current, int oldestReadable,
                                                      Scope scope) {
        if (current < 1) {
            throw new IllegalArgumentException(
                    "'" + id + "' declares current version " + current
                    + "; versions start at 1");
        }
        if (oldestReadable < 1 || oldestReadable > current) {
            throw new IllegalArgumentException(
                    "'" + id + "' can read back to " + oldestReadable
                    + " but writes " + current + "; the oldest readable version must be between "
                    + "1 and the current one");
        }

        FormatVersion format = new FormatVersion(id, displayName, current, oldestReadable, scope);
        FormatVersion existing = REGISTERED.putIfAbsent(id, format);
        if (existing != null) {
            if (existing.current != current || existing.oldestReadable != oldestReadable
                    || existing.scope != scope) {
                throw new IllegalArgumentException(
                        "'" + id + "' is already registered as "
                        + existing + " and cannot be redefined as " + format);
            }
            return existing;
        }
        return format;
    }

    /**
     * @param id a format identifier.
     * @return the registered format, or {@code null} if this build does not know it.
     */
    public static synchronized FormatVersion find(Identifier id) {
        return REGISTERED.get(id);
    }

    /**
     * @param scope which kind of format.
     * @return every registered format of that scope, in registration order.
     */
    public static synchronized Collection<FormatVersion> allOf(Scope scope) {
        return REGISTERED.values().stream().filter(format -> format.scope == scope).toList();
    }

    /** @return every registered format, in registration order. */
    public static synchronized Collection<FormatVersion> all() {
        return Collections.unmodifiableCollection(new LinkedHashMap<>(REGISTERED).values());
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the identifier naming this format. */
    public Identifier id() {
        return id;
    }

    /** @return the human-readable name used in messages. */
    public String displayName() {
        return displayName;
    }

    /** @return the revision this build writes. */
    public int current() {
        return current;
    }

    /** @return the oldest revision this build can upgrade from. */
    public Scope scope() {
        return scope;
    }

    /** @return the oldest revision this build can read. */
    public int oldestReadable() {
        return oldestReadable;
    }

    /** @return {@code true} if this format has any older revision it can upgrade. */
    public boolean hasMigrations() {
        return oldestReadable < current;
    }

    // ===============================================================
    // Checking
    // ===============================================================

    /**
     * Judges a stored revision without throwing.
     *
     * @param found the revision read from the data.
     * @return the verdict.
     */
    public Compatibility check(int found) {
        if (found == current) return Compatibility.CURRENT;
        if (found > current) return Compatibility.TOO_NEW;
        if (found >= oldestReadable) return Compatibility.UPGRADABLE;
        return Compatibility.TOO_OLD;
    }

    /**
     * Verifies a stored revision can be read, failing with a message that says what
     * to do about it.
     *
     * @param found the revision read from the data.
     * @return {@code found}, so a decoder can check and capture in one expression.
     * @throws IllegalArgumentException if the revision cannot be read.
     */
    public int require(int found) {
        Compatibility verdict = check(found);
        if (verdict.isReadable()) {
            return found;
        }
        throw new IllegalArgumentException(describeFailure(found, verdict));
    }

    /**
     * @param found   the revision read from the data.
     * @param verdict its verdict.
     * @return a message naming the cause and the remedy.
     */
    public String describeFailure(int found, Compatibility verdict) {
        return displayName + " " + explain(found, verdict);
    }

    /**
     * The same explanation without a log prefix, so a reader can fold it into an
     * error of its own.
     *
     * <p>Every format reader in the engine already names the file it was reading
     * and throws its own exception type, and both are worth keeping:
     * \"player.strentity\" is version 600, written by a newer build" reads better
     * than either half alone. This returns the half that is this class's to say.
     *
     * <p>The remedy follows the {@link Scope}. A save can be opened by an older build
     * and written forward; an asset cannot, and telling somebody to try is worse than
     * saying nothing.
     *
     * @param found   the revision read from the data.
     * @param verdict its verdict.
     * @return a sentence beginning "is version ...".
     */
    public String explain(int found, Compatibility verdict) {
        return switch (verdict) {
            case TOO_NEW -> "is version " + found + ", written by a newer build; this one"
                    + " writes " + current + ". " + (scope == Scope.SAVE
                    ? "Update the engine rather than opening this save."
                    : "Update the engine, or re-export the asset from a matching exporter.");
            case TOO_OLD -> "is version " + found + ", older than the oldest this build can"
                    + " read (" + oldestReadable + "). " + (scope == Scope.SAVE
                    ? "Open it with an older engine and save it forward first."
                    : "Re-export it from a current exporter.");
            case UNKNOWN -> "is not a format this build knows.";
            case CURRENT, UPGRADABLE -> "is version " + found + ", which is readable.";
        };
    }

    @Override
    public String toString() {
        return hasMigrations()
                ? id + " v" + current + " (reads from v" + oldestReadable + ")"
                : id + " v" + current;
    }
}
