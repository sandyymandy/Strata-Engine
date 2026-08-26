package engine.strata.api.content;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.schema.DataSchema;
import engine.strata.api.registry.Identifier;

import java.util.function.BiFunction;

/**
 * A kind of data-driven content: where its files live, what shape they have, and the Java
 * that turns one into an object.
 *
 * <pre>{@code
 * public static final ContentType<Material> MATERIALS = ContentType.of(
 *         Identifier.ofEngine("materials"),
 *         "materials", ".strmat",
 *         MATERIAL_SCHEMA,
 *         (id, data) -> Material.of(data));
 * }</pre>
 *
 * <p><b>This is the line between data and code, and it is drawn here on purpose.</b> A
 * content type is declared in Java, with a Java function that reads it. Data supplies
 * instances and configuration; it cannot introduce a kind of thing the engine has no code
 * for. Adding a new <em>behaviour</em> is still writing Java &mdash; what data gets to
 * decide is how much of it there is and how it is set up.
 *
 * @param <T>       what one file becomes.
 * @param id        names the kind, for enumeration and for messages.
 * @param directory the path under a namespace, such as {@code "materials/blocks"}.
 * @param extension the file extension, including the dot.
 * @param schema    the shape every file of this kind is read against.
 * @param reader    turns one validated file into an object; the identifier is the entry's
 *                  own name, with the directory and extension stripped.
 */
public record ContentType<T>(
        Identifier                                  id,
        String                                      directory,
        String                                      extension,
        DataSchema                                  schema,
        BiFunction<Identifier, DataContainer, T>    reader
) {

    /**
     * @param <T>       what one file becomes.
     * @param id        names the kind.
     * @param directory the path under a namespace.
     * @param extension the file extension, including the dot.
     * @param schema    the shape every file of this kind is read against.
     * @param reader    turns one validated file into an object.
     * @return the declaration, which still has to be registered with {@link Content}.
     */
    public static <T> ContentType<T> of(Identifier id, String directory, String extension,
                                        DataSchema schema,
                                        BiFunction<Identifier, DataContainer, T> reader) {
        return new ContentType<>(id, directory, extension, schema, reader);
    }

    /**
     * The file an entry is read from: {@code strata:stone} in
     * {@code materials/blocks} with {@code .strmat} lives at
     * {@code strata:materials/blocks/stone.strmat}.
     *
     * @param entry the entry's name.
     * @return the asset identifier of its file.
     */
    public Identifier fileOf(Identifier entry) {
        return Identifier.of(entry.namespace, prefix() + entry.path + extension);
    }

    /**
     * The path every file of this kind sits under, ending in a slash, or empty.
     *
     * <p>Empty is a real answer rather than a degenerate one: a material is named by its
     * whole asset path, {@code strata:materials/blocks/stone}, because a model refers to
     * one by that name. A block model is named {@code strata:stone} and lives under
     * {@code models/blocks}. Both conventions exist in the assets already, and inventing
     * a third to make them uniform would rename every file in the tree.
     */
    public String prefix() {
        return directory.isEmpty() || directory.endsWith("/") ? directory : directory + "/";
    }

    /**
     * The reverse: which entry a file is, or {@code null} if that file is not one of these
     * at all.
     *
     * @param file an asset identifier.
     * @return the entry's name, or {@code null}.
     */
    public Identifier entryOf(Identifier file) {
        String prefix = prefix();
        if (!file.path.startsWith(prefix) || !file.path.endsWith(extension)) {
            return null;
        }
        String name = file.path.substring(prefix.length(),
                file.path.length() - extension.length());
        return name.isEmpty() ? null : Identifier.of(file.namespace, name);
    }

    @Override
    public String toString() {
        return id + " (" + prefix() + "*" + extension + ")";
    }
}
