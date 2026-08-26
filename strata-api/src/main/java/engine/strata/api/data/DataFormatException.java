package engine.strata.api.data;

import java.util.List;

/**
 * A file somebody wrote is not the file the engine can read.
 *
 * <p>One exception type for every authored format, because every one of them fails the
 * same way: a file, a place inside it, and what was expected there. Before this, each
 * reader had its own type or none, and half of them named neither the file nor the field.
 *
 * <p>A message reads as a sentence somebody can act on without opening the reader:
 *
 * <pre>
 * "materials/blocks/grass.strmat" is not readable:
 *   - materials.top.albedo: expected an identifier, found 3
 *   - materials.side: expected an object, found a string
 * </pre>
 *
 * <p>Several problems are carried at once on purpose. A file with four mistakes in it
 * should be fixed once, not four times.
 */
public class DataFormatException extends RuntimeException {

    private final String source;

    /**
     * @param source   the file, quoted in the message.
     * @param problems what is wrong with it, one per line.
     */
    public DataFormatException(String source, List<String> problems) {
        super(describe(source, problems));
        this.source = source;
    }

    /**
     * @param source  the file, quoted in the message.
     * @param problem what is wrong with it.
     */
    public DataFormatException(String source, String problem) {
        this(source, List.of(problem));
    }

    /**
     * @param source  the file, quoted in the message.
     * @param problem what is wrong with it.
     * @param cause   the underlying failure.
     */
    public DataFormatException(String source, String problem, Throwable cause) {
        super(describe(source, List.of(problem)), cause);
        this.source = source;
    }

    /** @return the file this is about. */
    public String source() {
        return source;
    }

    private static String describe(String source, List<String> problems) {
        if (problems.size() == 1) {
            return "\"" + source + "\" " + problems.getFirst();
        }
        StringBuilder message = new StringBuilder("\"")
                .append(source)
                .append("\" is not readable:");
        for (String problem : problems) {
            message.append("\n  - ").append(problem);
        }
        return message.toString();
    }
}
