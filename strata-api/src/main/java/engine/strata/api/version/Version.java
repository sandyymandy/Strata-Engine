package engine.strata.api.version;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// ===============================================================
// Version
// ===============================================================

/**
 * A dotted numeric version with an optional pre-release suffix, such as
 * {@code 1.2.3} or {@code 1.4.0-beta.2}.
 *
 * <p>For things that evolve on a human release cycle: the engine build, the addon
 * API, an addon itself. <strong>Not</strong> for stored data formats &mdash; those
 * use {@link FormatVersion}, a plain counter, because a save format has no
 * meaningful notion of a minor or patch release. Conflating the two is the mistake
 * this split exists to prevent: it invites gating a data read on an engine version,
 * which breaks every world on every release.
 *
 * <p>Numeric components compare left to right, with missing trailing components read
 * as zero, so {@code 1.2} and {@code 1.2.0} are the same version.
 *
 * <h2>Qualifiers</h2>
 *
 * <table>
 *   <caption>The two suffixes and what they mean</caption>
 *   <tr><th>Kind</th><th>Separator</th><th>Example</th><th>Affects order?</th></tr>
 *   <tr><td>Pre-release</td><td>{@code -}</td><td>{@code 1.4.0-beta.2}</td>
 *       <td><b>Yes</b> &mdash; lower than {@code 1.4.0}</td></tr>
 *   <tr><td>Build metadata</td><td>{@code +}</td><td>{@code 1.4.0+a1b2c3d}</td>
 *       <td><b>No</b> &mdash; equal to {@code 1.4.0}</td></tr>
 * </table>
 *
 * <p>A pre-release sorts <em>before</em> its release &mdash; {@code 1.4.0-beta.2} is
 * on the way to {@code 1.4.0}, not past it &mdash; and pre-releases of the same
 * version order by {@linkplain Stage stage} and then by iteration:
 *
 * <pre>
 * 1.2.2-alpha.2  &lt;  1.2.2-alpha.4  &lt;  1.2.2-alpha.10
 *                &lt;  1.2.2-beta.3   &lt;  1.2.2-rc.4     &lt;  1.2.2
 * </pre>
 *
 * <p>Comparing the suffixes as plain text would get the stages right by accident of
 * the alphabet and the iterations wrong every time, ranking {@code alpha.10} below
 * {@code alpha.2}. The iteration is therefore parsed and compared numerically.
 *
 * <p>{@code stage.number} is the canonical form, and {@link #canonical()} emits it.
 * Parsing is lenient about how it was written &mdash; {@code beta.2}, {@code beta2}
 * and {@code BETA-2} are the same pre-release &mdash; because a version string
 * arrives from a manifest somebody typed, and being strict on input buys nothing that
 * being canonical on output does not.
 *
 * <p>Build metadata identifies which build produced a release, typically a commit
 * hash from CI, and two builds of the same release are the same release. It is
 * therefore discarded before any comparison rather than being mistaken for a
 * pre-release, which would rank a build of {@code 1.4.0} below {@code 1.4.0} itself.
 *
 * <p>Immutable and safe to share.
 */
public final class Version implements Comparable<Version> {

    /**
     * A pre-release stage, in release order.
     *
     * <p>Ranked rather than compared by name so the ordering is a stated rule instead
     * of a property of the alphabet that happens to hold for three particular words.
     */
    public enum Stage {

        /**
         * A suffix this build does not recognise, such as {@code -snapshot}.
         *
         * <p>Sorts before every known stage, and alphabetically among other unknowns.
         * Treating an unrecognised suffix as the earliest possible state is the
         * conservative reading: it can only cause a build to be considered older than
         * it is, which fails towards refusing an upgrade rather than towards applying
         * one that was never tested.
         */
        UNKNOWN(-1),

        /** Early, unstable. */
        ALPHA(0),

        /** Feature-complete, still stabilising. */
        BETA(1),

        /** Release candidate. */
        RC(2);

        private final int rank;

        Stage(int rank) {
            this.rank = rank;
        }

        /** @return the ordering rank; higher is closer to release. */
        public int rank() {
            return rank;
        }
    }

    /**
     * A parsed pre-release suffix.
     *
     * @param stage  the release stage.
     * @param number the iteration within that stage; {@code 0} when the suffix
     *               carries no number, so {@code alpha} precedes {@code alpha1}.
     * @param label  the suffix exactly as written, preserved for display.
     */
    public record PreRelease(Stage stage, int number, String label)
            implements Comparable<PreRelease> {

        @Override
        public int compareTo(PreRelease other) {
            if (stage != other.stage) {
                return Integer.compare(stage.rank(), other.stage.rank());
            }
            if (stage == Stage.UNKNOWN) {
                /* Nothing better to go on than the text itself. */
                return label.compareToIgnoreCase(other.label);
            }
            return Integer.compare(number, other.number);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** {@code alpha}, {@code alpha2}, {@code alpha.2}, {@code ALPHA-2}. */
    private static final Pattern PRE_RELEASE =
            Pattern.compile("([A-Za-z]+)[.\\-_]?(\\d*)");

    private final int[] components;
    private final PreRelease preRelease;
    private final String display;

    private Version(int[] components, PreRelease preRelease, String display) {
        this.components = components;
        this.preRelease = preRelease;
        this.display = display;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param major the major component.
     * @param minor the minor component.
     * @param patch the patch component.
     * @return the release version.
     */
    public static Version of(int major, int minor, int patch) {
        return new Version(new int[]{major, minor, patch}, null,
                major + "." + minor + "." + patch);
    }

    /**
     * Parses a version string.
     *
     * <p>Accepts any number of dot-separated numeric components, an optional
     * {@code -suffix} pre-release, and optional {@code +metadata} which is discarded.
     * Lenient about component count because manifests write {@code "1.2"} as often as
     * {@code "1.2.0"}, and treating those as different versions would surprise for no
     * benefit.
     *
     * @param raw the version string.
     * @return the parsed version.
     * @throws IllegalArgumentException if a numeric component is not a number.
     */
    public static Version parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "A version string must not be empty");
        }

        String trimmed = raw.trim();

        /* Build metadata identifies a build, not a release, and never affects order. */
        int metadataAt = trimmed.indexOf('+');
        String withoutMetadata = metadataAt < 0 ? trimmed : trimmed.substring(0, metadataAt);

        int suffixAt = withoutMetadata.indexOf('-');
        String numericPart = suffixAt < 0 ? withoutMetadata : withoutMetadata.substring(0, suffixAt);
        String suffix = suffixAt < 0 ? null : withoutMetadata.substring(suffixAt + 1);

        String[] parts = numericPart.split("\\.", -1);
        int[] components = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                components[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        "'" + parts[i] + "' in version '" + raw
                        + "' is not a number", e);
            }
            if (components[i] < 0) {
                throw new IllegalArgumentException(
                        "Version '" + raw + "' has a negative component");
            }
        }

        return new Version(components, parsePreRelease(suffix), withoutMetadata);
    }

    private static PreRelease parsePreRelease(String suffix) {
        if (suffix == null || suffix.isEmpty()) {
            return null;
        }

        Matcher matcher = PRE_RELEASE.matcher(suffix);
        if (!matcher.matches()) {
            return new PreRelease(Stage.UNKNOWN, 0, suffix);
        }

        Stage stage = switch (matcher.group(1).toLowerCase(Locale.ROOT)) {
            case "alpha" -> Stage.ALPHA;
            case "beta" -> Stage.BETA;
            case "rc" -> Stage.RC;
            default -> Stage.UNKNOWN;
        };
        String digits = matcher.group(2);
        int number = digits.isEmpty() ? 0 : Integer.parseInt(digits);
        return new PreRelease(stage, number, suffix);
    }

    // ===============================================================
    // Access
    // ===============================================================

    /** @return the major component, or {@code 0} if absent. */
    public int major() {
        return componentAt(0);
    }

    /** @return the minor component, or {@code 0} if absent. */
    public int minor() {
        return componentAt(1);
    }

    /** @return the patch component, or {@code 0} if absent. */
    public int patch() {
        return componentAt(2);
    }

    /**
     * @param index a zero-based component position.
     * @return that component, or {@code 0} beyond the end. Trailing components are
     *         implicitly zero, so {@code 1.2} really is {@code 1.2.0}.
     */
    public int componentAt(int index) {
        return index >= 0 && index < components.length ? components[index] : 0;
    }

    /** @return the pre-release suffix as written, or {@code null} for a release. */
    public String preRelease() {
        return preRelease == null ? null : preRelease.label();
    }

    /** @return the parsed pre-release, or {@code null} for a release. */
    public PreRelease preReleaseInfo() {
        return preRelease;
    }

    /** @return the pre-release stage, or {@code null} for a release. */
    public Stage stage() {
        return preRelease == null ? null : preRelease.stage();
    }

    /** @return the iteration within the stage, or {@code -1} for a release. */
    public int stageNumber() {
        return preRelease == null ? -1 : preRelease.number();
    }

    /** @return {@code true} if this carries a pre-release suffix. */
    public boolean isPreRelease() {
        return preRelease != null;
    }

    /**
     * @param other another version.
     * @return {@code true} if both share a major component. The usual shorthand for
     *         "compatible" under a policy of additive-only minor releases.
     */
    public boolean sameMajorAs(Version other) {
        return major() == other.major();
    }

    // ===============================================================
    // Comparison
    // ===============================================================

    @Override
    public int compareTo(Version other) {
        int length = Math.max(components.length, other.components.length);
        for (int i = 0; i < length; i++) {
            int difference = Integer.compare(componentAt(i), other.componentAt(i));
            if (difference != 0) {
                return difference;
            }
        }

        /*
         * Numerically equal, so the pre-release decides. A release outranks every
         * pre-release of the same number, and pre-releases order by stage then
         * iteration.
         */
        if (preRelease == null && other.preRelease == null) return 0;
        if (preRelease == null) return 1;
        if (other.preRelease == null) return -1;
        return preRelease.compareTo(other.preRelease);
    }

    /** @param other another version. @return {@code true} if this is strictly newer. */
    public boolean isNewerThan(Version other) {
        return compareTo(other) > 0;
    }

    /** @param other another version. @return {@code true} if this is strictly older. */
    public boolean isOlderThan(Version other) {
        return compareTo(other) < 0;
    }

    /**
     * @return this version written in the canonical form, {@code 1.4.0-beta.2}:
     *         three numeric components, and a pre-release as {@code stage.number}.
     *         {@link #toString()} preserves whatever was parsed instead, so a
     *         manifest string round-trips unchanged; use this when the output is the
     *         engine's own and consistency matters more.
     */
    public String canonical() {
        StringBuilder text = new StringBuilder()
                .append(major()).append('.').append(minor()).append('.').append(patch());
        for (int i = 3; i < components.length; i++) {
            text.append('.').append(components[i]);
        }
        if (preRelease != null) {
            text.append('-');
            if (preRelease.stage() == Stage.UNKNOWN) {
                text.append(preRelease.label());
            } else {
                text.append(preRelease.stage().name().toLowerCase(Locale.ROOT))
                        .append('.').append(preRelease.number());
            }
        }
        return text.toString();
    }

    @Override
    public String toString() {
        return display;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Version other && compareTo(other) == 0;
    }

    @Override
    public int hashCode() {
        /*
         * Must agree with equals, which ignores trailing zeroes and build metadata —
         * so 1.2 and 1.2.0 have to hash alike, and the raw label cannot be used.
         */
        int hash = preRelease == null ? 0
                : Objects.hash(preRelease.stage(), preRelease.number());
        int significant = components.length;
        while (significant > 0 && components[significant - 1] == 0) {
            significant--;
        }
        return 31 * hash + Arrays.hashCode(Arrays.copyOf(components, significant));
    }
}
