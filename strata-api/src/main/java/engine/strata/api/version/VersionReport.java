package engine.strata.api.version;

import engine.strata.api.registry.Identifier;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// VersionReport
// ===============================================================

/**
 * What a {@link VersionManifest} looks like from this build's point of view: one
 * verdict per format, and a summary of whether the save can be opened.
 *
 * <p>Produced before anything is read, so a caller can decide once instead of
 * discovering the problem mid-load. The whole point is that it lists <em>every</em>
 * problem rather than the first: a save two engine releases ahead will have several
 * formats out of range, and reporting only the first turns one upgrade into a
 * sequence of failed attempts.
 *
 * @param entries one verdict per format recorded in the manifest.
 */
public record VersionReport(List<Entry> entries) {

    /**
     * One format's verdict.
     *
     * @param format  the format identifier.
     * @param found   the revision recorded in the save.
     * @param verdict how it compares to what this build can read.
     * @param known   this build's descriptor for it, or {@code null} when the format
     *                is {@link Compatibility#UNKNOWN}.
     */
    public record Entry(Identifier format, int found, Compatibility verdict, FormatVersion known) {

        /** @return the name to use in a message. */
        public String displayName() {
            return known == null ? format.toString() : known.displayName();
        }

        @Override
        public String toString() {
            String expected = known == null ? "?" : String.valueOf(known.current());
            return displayName() + " v" + found + " (this build writes v" + expected + ") — "
                    + verdict.describe();
        }
    }

    public VersionReport {
        entries = List.copyOf(entries);
    }

    // ===============================================================
    // Verdict
    // ===============================================================

    /**
     * @return {@code true} if every recorded format can be read, upgrading where
     *         needed. The single question a loader asks before opening a save.
     */
    public boolean isReadable() {
        return problems().isEmpty();
    }

    /** @return {@code true} if anything will be upgraded on load. */
    public boolean needsUpgrade() {
        return entries.stream().anyMatch(entry -> entry.verdict() == Compatibility.UPGRADABLE);
    }

    /** @return {@code true} if anything was written by a newer build. */
    public boolean isFromNewerBuild() {
        return entries.stream().anyMatch(entry -> entry.verdict() == Compatibility.TOO_NEW);
    }

    /** @return every entry that cannot simply be read. */
    public List<Entry> problems() {
        List<Entry> problems = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.verdict().isProblem()) {
                problems.add(entry);
            }
        }
        return problems;
    }

    /**
     * @param verdict a verdict to filter by.
     * @return every entry with that verdict.
     */
    public List<Entry> withVerdict(Compatibility verdict) {
        List<Entry> matching = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.verdict() == verdict) {
                matching.add(entry);
            }
        }
        return matching;
    }

    // ===============================================================
    // Presentation
    // ===============================================================

    /**
     * @return a multi-line summary naming every format that is not current, suitable
     *         for a log or a world-select screen. Empty when everything matches, so
     *         a caller can print it unconditionally without producing noise for the
     *         ordinary case.
     */
    public String describe() {
        StringBuilder summary = new StringBuilder();
        for (Entry entry : entries) {
            if (entry.verdict() == Compatibility.CURRENT) {
                continue;
            }
            if (!summary.isEmpty()) {
                summary.append(System.lineSeparator());
            }
            summary.append("  ").append(entry);
        }
        return summary.toString();
    }

    @Override
    public String toString() {
        return "VersionReport[" + entries.size() + " formats, "
                + problems().size() + " problems]";
    }
}
