package engine.strata.api.version;

// ===============================================================
// Compatibility
// ===============================================================

/**
 * The verdict on one stored structure's version against what this build can read.
 *
 * <p>Five outcomes rather than a boolean, because the four failure modes call for
 * genuinely different responses and a caller that cannot tell them apart can only
 * refuse everything. "Written by a newer build" means update the engine; "older than
 * anything I can upgrade" means the save is past its support window; "I have never
 * heard of this format" means an addon is missing. Collapsing those into "cannot
 * read" produces the class of error message that tells a player nothing.
 */
public enum Compatibility {

    /** Exactly the version this build writes. Nothing to do. */
    CURRENT,

    /**
     * Older, but within the readable range. Reads through a migration and is written
     * back at the current version.
     */
    UPGRADABLE,

    /**
     * Older than anything this build can upgrade from. The migration path existed
     * once and has since been dropped; an older engine can still open it and save it
     * forward.
     */
    TOO_OLD,

    /**
     * Written by a newer build. Nothing can be done here &mdash; a format this build
     * has never seen cannot be guessed at, and reading it anyway is how a save gets
     * silently corrupted.
     */
    TOO_NEW,

    /**
     * The format itself is not one this build knows, so its version means nothing.
     * Usually an addon that is no longer installed.
     */
    UNKNOWN;

    /** @return {@code true} if data at this verdict can be loaded, possibly after upgrading. */
    public boolean isReadable() {
        return this == CURRENT || this == UPGRADABLE;
    }

    /** @return {@code true} if loading would lose or misread data. */
    public boolean isProblem() {
        return !isReadable();
    }

    /**
     * @return a short phrase naming the state, for a log line or a world-select
     *         screen.
     */
    public String describe() {
        return switch (this) {
            case CURRENT -> "current";
            case UPGRADABLE -> "out of date, will be upgraded";
            case TOO_OLD -> "too old to upgrade";
            case TOO_NEW -> "from a newer build";
            case UNKNOWN -> "unknown to this build";
        };
    }
}
