package engine.strata.client.render.entity.format;

// ===============================================================
// EntityModelFormatException
// ===============================================================

/**
 * Thrown when an entity asset cannot be read as what it claims to be.
 *
 * <p>Every case is the same case: the bytes on disk do not describe a model this
 * build can load, and no amount of guessing turns them into one. A truncated
 * file, a magic number that is not {@code STRM}, a string index pointing past
 * the string table, a version from a newer exporter &mdash; none of these are
 * recoverable, and continuing past one produces geometry that is silently wrong
 * rather than absent, which is far harder to diagnose.
 *
 * <p>The message always names the source file, because a model failing to load
 * is discovered as "the entity is invisible" and the first question is always
 * <em>which</em> asset.
 */
public final class EntityModelFormatException extends RuntimeException {

    public EntityModelFormatException(String message) {
        super(message);
    }

    public EntityModelFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
