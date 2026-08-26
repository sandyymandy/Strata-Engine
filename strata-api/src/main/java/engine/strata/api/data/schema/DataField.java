package engine.strata.api.data.schema;

/**
 * One field of a {@link DataSchema}: what it is called, what it may hold, whether it has to
 * be there, and what it means when it is not.
 *
 * @param name     the key as an author writes it.
 * @param kind     what may be written there.
 * @param required whether a file without it is refused.
 * @param fallback what an absent field becomes, or {@code null} if it stays absent. Always
 *                 {@code null} for a required field.
 * @param nested   for {@link DataKind#OBJECT} and {@link DataKind#MAP}, the schema each
 *                 value is read against; {@code null} otherwise.
 * @param elements for {@link DataKind#LIST}, what its elements are; {@code null} otherwise.
 */
public record DataField(
        String    name,
        DataKind  kind,
        boolean   required,
        Object    fallback,
        DataSchema nested,
        DataKind  elements
) {

    /**
     * @return a phrase naming what this field expects, for a message to whoever wrote the
     *         file.
     */
    public String expectation() {
        if (kind == DataKind.LIST && elements != null) {
            return "a list of " + elements.description();
        }
        return kind.description();
    }

    /** @return {@code true} if an absent field is filled in rather than left out. */
    public boolean hasFallback() {
        return fallback != null;
    }
}
