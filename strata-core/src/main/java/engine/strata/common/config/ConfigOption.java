package engine.strata.common.config;

import java.util.function.Function;

// ===============================================================
// ConfigOption
// ===============================================================

/**
 * One setting: what it is called, what it is when nobody has said, what it means, and how
 * it is read and written.
 *
 * <p>Declared rather than parsed. The fallback, the comment in the written file and the
 * round trip all follow from these four facts, because they are the same four every time.
 *
 * @param <T> the value's type.
 */
public final class ConfigOption<T> {

    private final String key;
    private final T defaultValue;
    private final String comment;
    private final Function<String, T> reader;
    private final Function<T, String> writer;

    private ConfigOption(String key, T defaultValue, String comment,
                         Function<String, T> reader, Function<T, String> writer) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("An option needs a key");
        }
        this.key = key;
        this.defaultValue = defaultValue;
        this.comment = comment;
        this.reader = reader;
        this.writer = writer;
    }

    // ===============================================================
    // Declaring
    // ===============================================================

    /**
     * An option whose text does not map to a type the engine ships, or whose reading is
     * its own rule &mdash; a seed taken as a number when it is one and hashed when it is
     * not, so a world named in words is the same world every time.
     */
    public static <T> ConfigOption<T> of(String key, T defaultValue, String comment,
                                         Function<String, T> reader, Function<T, String> writer) {
        return new ConfigOption<>(key, defaultValue, comment, reader, writer);
    }

    public static ConfigOption<String> ofString(String key, String defaultValue, String comment) {
        return new ConfigOption<>(key, defaultValue, comment, value -> value, value -> value);
    }

    public static ConfigOption<Integer> ofInt(String key, int defaultValue, String comment) {
        return new ConfigOption<>(key, defaultValue, comment,
                Integer::parseInt, String::valueOf);
    }

    public static ConfigOption<Long> ofLong(String key, long defaultValue, String comment) {
        return new ConfigOption<>(key, defaultValue, comment,
                Long::parseLong, String::valueOf);
    }

    public static ConfigOption<Double> ofDouble(String key, double defaultValue, String comment) {
        return new ConfigOption<>(key, defaultValue, comment,
                Double::parseDouble, String::valueOf);
    }

    /**
     * A flag.
     *
     * <p>Parsed strictly rather than through {@code Boolean.parseBoolean}, which answers
     * {@code false} to anything it does not recognise &mdash; so a typo would read as a
     * deliberate "off" instead of as the mistake it is.
     */
    public static ConfigOption<Boolean> ofBoolean(String key, boolean defaultValue, String comment) {
        return new ConfigOption<>(key, defaultValue, comment,
                value -> {
                    if (value.equalsIgnoreCase("true")) {
                        return Boolean.TRUE;
                    }
                    if (value.equalsIgnoreCase("false")) {
                        return Boolean.FALSE;
                    }
                    throw new IllegalArgumentException("expected true or false");
                },
                String::valueOf);
    }

    // ===============================================================
    // Access
    // ===============================================================

    public String key() {
        return key;
    }

    public T defaultValue() {
        return defaultValue;
    }

    /** @return what this setting is for, written above it in the file. May be {@code null}. */
    public String comment() {
        return comment;
    }

    /** @throws RuntimeException if the text is not one of these; the caller falls back. */
    T read(String text) {
        return reader.apply(text);
    }

    String write(T value) {
        return writer.apply(value);
    }
}
