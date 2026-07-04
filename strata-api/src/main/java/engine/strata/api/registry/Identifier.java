package engine.strata.api.registry;

import java.util.Objects;

/**
 * An immutable namespaced identifier of the form {@code namespace:path}.
 *
 * <p>Identifiers uniquely name every registered object in the engine
 * (blocks, items, sounds, registries, plugins, etc.) and are used as keys
 * in all {@link Registry Registries}.
 *
 * <p>Examples:
 * <ul>
 *   <li>{@code strata:stone} — engine built-in</li>
 *   <li>{@code my_plugin:cool_sword} — declared by a plugin</li>
 *   <li>{@code strata:blocks} — a registry name</li>
 * </ul>
 *
 * <p>Parsing rules (via {@link #splitOn}):
 * <ul>
 *   <li>{@code "namespace:path"} → {@code Identifier(namespace, path)}</li>
 *   <li>{@code ":path"} → {@code Identifier("strata", path)} (engine namespace)</li>
 *   <li>{@code "path"} → {@code Identifier("strata", path)} (engine namespace implied)</li>
 * </ul>
 *
 * <p>Valid characters:
 * <ul>
 *   <li>Namespace: {@code [a-z0-9_.-]}</li>
 *   <li>Path: {@code [a-z0-9/._-]}</li>
 * </ul>
 */
public final class Identifier {

    /** The namespace used for all built-in engine identifiers. */
    public static final String ENGINE_NAMESPACE = "strata";

    public final String namespace;
    public final String path;

    // ===============================================================
    // Construction
    // ===============================================================

    private Identifier(String namespace, String path) {
        assert isNamespaceValid(namespace);
        assert isPathValid(path);
        this.namespace = namespace;
        this.path      = path;
    }

    private static Identifier ofValidated(String namespace, String path) {
        return new Identifier(validateNamespace(namespace, path), validatePath(namespace, path));
    }

    // ===============================================================
    // Factory Methods
    // ===============================================================

    /**
     * Creates an {@link Identifier} with an explicit namespace and path.
     * No validation is performed.
     *
     * @param namespace the namespace component.
     * @param path      the path component.
     * @return a new {@link Identifier}.
     */
    public static Identifier of(String namespace, String path) {
        return new Identifier(namespace, path);
    }

    /**
     * Parses a combined {@code "namespace:path"} string, falling back to the
     * engine namespace on bare paths or when the delimiter is at position 0.
     *
     * @param id the combined identifier string.
     * @return a validated {@link Identifier}.
     */
    public static Identifier of(String id) {
        return splitOn(id, ':');
    }

    /**
     * Creates a validated {@link Identifier} in the engine ({@code "strata"}) namespace.
     *
     * @param path the path component; must satisfy {@link #isPathValid(String)}.
     * @return a new {@link Identifier} with namespace {@code "strata"}.
     * @throws InvalidIdentifierException if {@code path} contains invalid characters.
     */
    public static Identifier ofEngine(String path) {
        return new Identifier(ENGINE_NAMESPACE, validatePath(ENGINE_NAMESPACE, path));
    }

    /**
     * Splits {@code id} on the given {@code delimiter} and returns a validated
     * {@link Identifier}. Falls back to the engine namespace if the delimiter is
     * absent or at position 0.
     *
     * @param id        the raw identifier string.
     * @param delimiter the character to split on (typically {@code ':'}).
     * @return a validated {@link Identifier}.
     * @throws InvalidIdentifierException if either component contains invalid characters.
     */
    public static Identifier splitOn(String id, char delimiter) {
        int i = id.indexOf(delimiter);
        if (i >= 0) {
            String path = id.substring(i + 1);
            if (i != 0) {
                String namespace = id.substring(0, i);
                return ofValidated(namespace, path);
            } else {
                return ofEngine(path);
            }
        } else {
            return ofEngine(id);
        }
    }

    // ===============================================================
    // Derivation
    // ===============================================================

    /**
     * Returns a new {@link Identifier} with the same namespace but a different path.
     *
     * <p>Useful when a plugin wants to derive sibling identifiers without
     * repeating the namespace. Example:
     * <pre>{@code
     * Identifier base  = Identifier.of("my_plugin:stone");
     * Identifier plank = base.withPath("plank");
     * // → my_plugin:plank
     * }</pre>
     *
     * @param newPath the replacement path; must satisfy {@link #isPathValid(String)}.
     * @return a new {@link Identifier} sharing this identifier's namespace.
     * @throws InvalidIdentifierException if {@code newPath} contains invalid characters.
     */
    public Identifier withPath(String newPath) {
        return new Identifier(namespace, validatePath(namespace, newPath));
    }

    /**
     * Returns a new {@link Identifier} whose path is this path with {@code suffix}
     * appended, separated by {@code /}.
     *
     * <p>Useful for building hierarchical asset paths from a root identifier. Example:
     * <pre>{@code
     * Identifier plugin = Identifier.of("my_plugin:core");
     * Identifier texture = plugin.child("textures/stone");
     * // → my_plugin:core/textures/stone
     * }</pre>
     *
     * @param suffix the path segment to append; must satisfy {@link #isPathValid(String)}.
     * @return a new child {@link Identifier}.
     * @throws InvalidIdentifierException if {@code suffix} contains invalid characters.
     */
    public Identifier child(String suffix) {
        return new Identifier(namespace, validatePath(namespace, path + "/" + suffix));
    }

    // ===============================================================
    // Validation
    // ===============================================================

    /**
     * Returns whether {@code path} is valid for use as an identifier path.
     *
     * @param path the path string to check.
     * @return {@code true} if every character satisfies {@link #isPathCharacterValid(char)}.
     */
    public static boolean isPathValid(String path) {
        for (int i = 0; i < path.length(); i++) {
            if (!isPathCharacterValid(path.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Returns whether {@code namespace} is valid for use as an identifier namespace.
     *
     * @param namespace the namespace string to check.
     * @return {@code true} if every character satisfies {@link #isNamespaceCharacterValid(char)}.
     */
    public static boolean isNamespaceValid(String namespace) {
        for (int i = 0; i < namespace.length(); i++) {
            if (!isNamespaceCharacterValid(namespace.charAt(i))) return false;
        }
        return true;
    }

    /**
     * Returns whether {@code character} is valid for use in identifier paths.
     *
     * @param character the character to test.
     * @return {@code true} for {@code [a-z0-9/._-]}.
     */
    public static boolean isPathCharacterValid(char character) {
        return character == '_'
            || character == '-'
            || character >= 'a' && character <= 'z'
            || character >= '0' && character <= '9'
            || character == '/'
            || character == '.';
    }

    /**
     * Returns whether {@code character} is valid for use in identifier namespaces.
     *
     * @param character the character to test.
     * @return {@code true} for {@code [a-z0-9_.-]}.
     */
    public static boolean isNamespaceCharacterValid(char character) {
        return character == '_'
            || character == '-'
            || character >= 'a' && character <= 'z'
            || character >= '0' && character <= '9'
            || character == '.';
    }

    private static String validateNamespace(String namespace, String path) {
        if (!isNamespaceValid(namespace)) {
            throw new InvalidIdentifierException(
                "Non [a-z0-9_.-] character in namespace of location: " + namespace + ":" + path);
        }
        return namespace;
    }

    private static String validatePath(String namespace, String path) {
        if (!isPathValid(path)) {
            throw new InvalidIdentifierException(
                "Non [a-z0-9/._-] character in path of location: " + namespace + ":" + path);
        }
        return path;
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    /** @return the namespace component of this identifier. */
    public String getNamespace() { return namespace; }

    /** @return the path component of this identifier. */
    public String getPath() { return path; }

    // ===============================================================
    // String Representations
    // ===============================================================

    /** @return this identifier as {@code "namespace:path"}. */
    @Override
    public String toString() { return namespace + ":" + path; }

    /**
     * Returns this identifier as {@code "namespace/path"}.
     *
     * <p>Produces the namespaced sub-path used when constructing directory
     * structures where namespace and path are separated by {@code /} rather
     * than {@code :}.
     *
     * @return this identifier as {@code "namespace/path"}.
     */
    public String toPath() { return namespace + "/" + path; }

    /**
     * Returns a full resource path by prepending {@code base} to this
     * identifier's {@code namespace/path} form.
     *
     * <p>This is the primary method for building namespaced resource paths.
     * Examples:
     * <pre>{@code
     * Identifier id = Identifier.of("strata", "textures/entities/cow.png");
     * id.getResourcePath("assets") // → "assets/strata/textures/entities/cow.png"
     * id.getResourcePath("data")   // → "data/strata/textures/entities/cow.png"
     * }</pre>
     *
     * @param base the root directory prefix (e.g. {@code "assets"}, {@code "data"}).
     * @return the full path string {@code "<base>/<namespace>/<path>"}.
     */
    public String getResourcePath(String base) { return base + "/" + namespace + "/" + path; }

    // ===============================================================
    // Equality
    // ===============================================================

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Identifier that = (Identifier) o;
        return Objects.equals(namespace, that.namespace)
            && Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() { return Objects.hash(namespace, path); }
}
