package dev.strata.core.registry;

import java.util.Objects;

/**
 * An immutable namespaced identifier of the form {@code namespace:path}.
 *
 * <p>Examples: {@code strata:stone}, {@code my_plugin:cool_item}.
 */
public final class ResourceLocation {

    public static final String DEFAULT_NAMESPACE = "strata";
    private static final char SEPARATOR = ':';

    private final String namespace;
    private final String path;

    /**
     * Parses a combined string of the form {@code "namespace:path"}.
     *
     * @throws IllegalArgumentException if the string is malformed.
     */
    public static ResourceLocation of(String combined) {
        int idx = combined.indexOf(SEPARATOR);
        if (idx < 1 || idx == combined.length() - 1) {
            throw new IllegalArgumentException(
                    "Invalid ResourceLocation '" + combined + "': must be 'namespace:path'");
        }
        return new ResourceLocation(combined.substring(0, idx), combined.substring(idx + 1));
    }

    /**
     * Creates a ResourceLocation with an explicit namespace and path.
     */
    public static ResourceLocation of(String namespace, String path) {
        return new ResourceLocation(namespace, path);
    }

    private ResourceLocation(String namespace, String path) {
        validate("namespace", namespace);
        validate("path",      path);
        this.namespace = namespace;
        this.path      = path;
    }

    public String namespace() { return namespace; }
    public String path()      { return path; }

    @Override public String  toString()             { return namespace + SEPARATOR + path; }
    @Override public boolean equals(Object o)        {
        if (this == o) return true;
        if (!(o instanceof ResourceLocation r)) return false;
        return namespace.equals(r.namespace) && path.equals(r.path);
    }
    @Override public int hashCode() { return Objects.hash(namespace, path); }

    // -------------------------------------------------------------------------

    private static void validate(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("ResourceLocation " + field + " must not be blank");
        }
        for (char c : value.toCharArray()) {
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '-' && c != '/') {
                throw new IllegalArgumentException(
                        "ResourceLocation " + field + " '" + value
                        + "' contains illegal character: '" + c + "'");
            }
        }
    }
}
