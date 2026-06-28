//==============================
// Identifier
//==============================
package dev.strata.core.registry;

import java.util.Objects;

/*
 * An immutable namespaced identifier of the form namespace:path.
 *
 * Identifiers uniquely name every registered object in the engine
 * (blocks, items, sounds, etc.) and are used as keys in all Registries.
 *
 * Examples:
 *   strata:stone         — engine built-in
 *   my_plugin:cool_sword — declared by a plugin
 *
 * Namespace valid characters : [a-z0-9_.-]
 * Path valid characters      : [a-z0-9/._-]
 *
 * Parsing rules (splitOn):
 *   "namespace:path"  -> Identifier(namespace, path)
 *   ":path"           -> Identifier("strata", path)   (engine namespace)
 *   "path"            -> Identifier("strata", path)   (engine namespace implied)
 */
public final class Identifier {

    public static final String ENGINE_NAMESPACE = "strata";

    public final String namespace;
    public final String path;

    //==============================
    // Construction
    //==============================

    private Identifier(String namespace, String path) {
        assert isNamespaceValid(namespace);
        assert isPathValid(path);
        this.namespace = namespace;
        this.path      = path;
    }

    private static Identifier ofValidated(String namespace, String path) {
        return new Identifier(validateNamespace(namespace, path), validatePath(namespace, path));
    }

    //==============================
    // Factory Methods
    //==============================

    /* Creates an Identifier with an explicit namespace and path. No validation is performed. */
    public static Identifier of(String namespace, String path) {
        return new Identifier(namespace, path);
    }

    /* Parses a combined "namespace:path" string. Falls back to engine namespace on bare paths. */
    public static Identifier of(String id) {
        return splitOn(id, ':');
    }

    /* Creates a validated Identifier in the engine ("strata") namespace. */
    public static Identifier ofEngine(String path) {
        return new Identifier(ENGINE_NAMESPACE, validatePath(ENGINE_NAMESPACE, path));
    }

    /*
     * Splits id on the given delimiter and returns a validated Identifier.
     * If the delimiter is absent or at position 0, the engine namespace is used.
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

    //==============================
    // Validation
    //==============================

    /* Returns whether path is valid for use as an Identifier path. */
    public static boolean isPathValid(String path) {
        for (int i = 0; i < path.length(); i++) {
            if (!isPathCharacterValid(path.charAt(i))) return false;
        }
        return true;
    }

    /* Returns whether namespace is valid for use as an Identifier namespace. */
    public static boolean isNamespaceValid(String namespace) {
        for (int i = 0; i < namespace.length(); i++) {
            if (!isNamespaceCharacterValid(namespace.charAt(i))) return false;
        }
        return true;
    }

    /* Returns whether character is valid for use in Identifier paths. */
    public static boolean isPathCharacterValid(char character) {
        return character == '_'
            || character == '-'
            || character >= 'a' && character <= 'z'
            || character >= '0' && character <= '9'
            || character == '/'
            || character == '.';
    }

    /* Returns whether character is valid for use in Identifier namespaces. */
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

    //==============================
    // Accessors
    //==============================

    public String getNamespace() { return namespace; }
    public String getPath()      { return path; }

    //==============================
    // String Representations
    //==============================

    /* Returns "namespace:path" */
    @Override
    public String toString() { return namespace + ":" + path; }

    /* Returns "namespace/path" — useful for asset folder structures. */
    public String toAssetBase() { return namespace + "/" + path; }

    /*
     * Returns the full asset path for a given folder and file extension.
     * Example: toAssetPath("textures", "png") -> "assets/my_plugin/textures/my_item.png"
     */
    public String toAssetPath(String folder, String extension) {
        return "assets/" + namespace + "/" + folder + "/" + path + "." + extension;
    }

    //==============================
    // Equality
    //==============================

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
