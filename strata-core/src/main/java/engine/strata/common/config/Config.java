package engine.strata.common.config;

import engine.strata.api.instance.InstancePaths;
import engine.strata.api.registry.Identifier;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// Config
// ===============================================================

/**
 * A named group of settings, and the file under this instance holding them.
 *
 * <p>Per instance without asking to be: the path comes from {@link InstancePaths}, which
 * resolves under the instance root this process was pointed at. A second instance is a
 * second set of settings and nothing here has a notion of scope, because there is only
 * ever one configs directory to have.
 */
public final class Config {

    private static final Logger LOG = CoreLogger.get(Config.class);

    private final Identifier id;
    private final Path file;
    private final String header;

    private final List<ConfigOption<?>> options = new ArrayList<>();
    private final Map<String, String> values = new LinkedHashMap<>();

    /**
     * Keys read from the file that no option claims.
     *
     * <p>Kept so a save writes them back. An older build reading a newer file must not
     * delete the settings it did not recognise, and a plugin's file must survive an engine
     * that has never heard of a single key in it &mdash; anything rewriting a file from
     * only what it understands loses data on downgrade.
     */
    private final Map<String, String> unknown = new LinkedHashMap<>();

    private Config(Identifier id, Path file, String header) {
        this.id = id;
        this.file = file;
        this.header = header;
    }

    /**
     * Declares a config living at {@code configs/<path>.properties} of this instance.
     *
     * @param id     the registry key, whose path also names the file.
     * @param header a line or two written at the top of the file, for whoever opens it.
     */
    public static Config of(Identifier id, String header) {
        return new Config(id, InstancePaths.configs().resolve(id.getPath() + ".properties"),
                header);
    }

    /** The same, at a path of its own, which is what a test and a plugin both want. */
    public static Config at(Identifier id, Path file, String header) {
        return new Config(id, file, header);
    }

    // ===============================================================
    // Declaring
    // ===============================================================

    /** Adds an option and returns it, so a declaration can be one statement. */
    public <T> ConfigOption<T> declare(ConfigOption<T> option) {
        for (ConfigOption<?> existing : options) {
            if (existing.key().equals(option.key())) {
                throw new IllegalStateException(
                        id + " already declares '" + option.key() + "'");
            }
        }
        options.add(option);
        return option;
    }

    // ===============================================================
    // Reading and writing values
    // ===============================================================

    /**
     * @return what the file says, or the default when it says nothing usable.
     *
     *         <p>A value that will not parse falls back and says which key it was. Refusing
     *         to start over a typo in one field is being down for the wrong reason; falling
     *         back in silence is running settings that do not match the file.
     */
    public <T> T get(ConfigOption<T> option) {
        String text = values.get(option.key());
        if (text == null || text.isBlank()) {
            return option.defaultValue();
        }
        try {
            return option.read(text.trim());
        } catch (RuntimeException malformed) {
            LOG.warn("{} has '{}' for {}, which is not usable ({}); using {}",
                    file.getFileName(), text.trim(), option.key(),
                    malformed.getMessage(), option.defaultValue());
            return option.defaultValue();
        }
    }

    /**
     * @return whether the file supplied a value for this option at all.
     *
     *         <p>Not the same question as whether {@link #get} returns the default: a
     *         setting whose absence means something other than its default &mdash; a blank
     *         seed asking for a random world rather than for world zero &mdash; has to
     *         tell the two apart.
     */
    public boolean isSet(ConfigOption<?> option) {
        String text = values.get(option.key());
        return text != null && !text.isBlank();
    }

    public <T> void set(ConfigOption<T> option, T value) {
        values.put(option.key(), option.write(value));
    }

    // ===============================================================
    // The file
    // ===============================================================

    /**
     * Reads the file, writing the commented defaults first if there is none.
     *
     * <p>A file that cannot be read leaves every option at its default rather than
     * throwing: a broken config should cost the settings in it, not the process.
     */
    public Config load() {
        values.clear();
        unknown.clear();

        if (!Files.isRegularFile(file)) {
            save();
            return this;
        }
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int equals = trimmed.indexOf('=');
                if (equals < 0) {
                    continue;
                }
                String key = trimmed.substring(0, equals).trim();
                String value = trimmed.substring(equals + 1).trim();
                if (declares(key)) {
                    values.put(key, value);
                } else {
                    unknown.put(key, value);
                }
            }
        } catch (IOException unreadable) {
            LOG.error("Could not read {}; every setting in it falls back to its default: {}",
                    file, unreadable.getMessage());
        }
        return this;
    }

    /**
     * Writes every option with its comment, then whatever the file held that nothing
     * claims.
     *
     * <p>Written to a temporary file and moved into place. In place, a crash mid-write
     * leaves a truncated config that the next boot silently replaces with defaults &mdash;
     * every setting gone and nothing to say so.
     */
    public void save() {
        StringBuilder out = new StringBuilder();
        if (header != null && !header.isBlank()) {
            for (String line : header.split("\n")) {
                out.append("# ").append(line).append('\n');
            }
            out.append('\n');
        }
        for (ConfigOption<?> option : options) {
            if (option.comment() != null && !option.comment().isBlank()) {
                for (String line : option.comment().split("\n")) {
                    out.append("# ").append(line).append('\n');
                }
            }
            out.append(option.key()).append('=').append(valueOrDefault(option)).append("\n\n");
        }
        if (!unknown.isEmpty()) {
            out.append("# Settings this build does not know about, kept as they were.\n");
            unknown.forEach((key, value) -> out.append(key).append('=').append(value).append('\n'));
        }

        try {
            Files.createDirectories(file.getParent());
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(temporary, out.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                /* Some filesystems cannot; a replacing move is still better than in place. */
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException unwritable) {
            LOG.error("Could not write {}: {}", file, unwritable.getMessage());
        }
    }

    private <T> String valueOrDefault(ConfigOption<T> option) {
        String text = values.get(option.key());
        return text != null ? text : option.write(option.defaultValue());
    }

    private boolean declares(String key) {
        for (ConfigOption<?> option : options) {
            if (option.key().equals(key)) {
                return true;
            }
        }
        return false;
    }

    // ===============================================================
    // Access
    // ===============================================================

    public Identifier id() {
        return id;
    }

    public Path file() {
        return file;
    }

    public List<ConfigOption<?>> options() {
        return List.copyOf(options);
    }
}
