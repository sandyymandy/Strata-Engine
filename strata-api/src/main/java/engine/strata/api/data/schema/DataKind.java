package engine.strata.api.data.schema;

import engine.strata.api.data.DataType;

/**
 * What a schema field may hold.
 *
 * <p>Deliberately smaller than {@link DataType}, which describes how a value is stored.
 * This describes what an author may write, and the two are not the same question: an
 * author writes a number, and whether it lands as an {@code int} or a {@code double} is
 * the reader's problem rather than theirs.
 */
public enum DataKind {

    /** Text. */
    TEXT("text"),

    /** A whole number. An author writing {@code 2.5} here is told so. */
    WHOLE("a whole number"),

    /** Any number, whole or not. */
    NUMBER("a number"),

    /** {@code true} or {@code false}. */
    FLAG("true or false"),

    /**
     * A name: {@code namespace:path}, checked as an {@link engine.strata.api.registry.Identifier}
     * where it is read rather than three files later.
     *
     * <p>This is the naming rule made checkable. Anything registered, referenced across a
     * boundary or resolved to an asset path is an identifier, and a schema is where that
     * stops being something to remember.
     */
    NAME("an identifier"),

    /** A nested object, described by a schema of its own. */
    OBJECT("an object"),

    /** A list, whose elements are all one kind. */
    LIST("a list"),

    /**
     * An object whose keys are the author's to choose &mdash; a set of textures, a set of
     * materials &mdash; with every value described by one schema.
     */
    MAP("an object of named entries"),

    /** Anything at all, for a block the engine passes through without reading. */
    ANY("anything");

    private final String description;

    DataKind(String description) {
        this.description = description;
    }

    /** @return how to name this kind in a message to whoever wrote the file. */
    public String description() {
        return description;
    }
}
