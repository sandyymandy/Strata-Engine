package engine.strata.server;

import engine.strata.api.registry.Identifier;
import engine.strata.common.config.Config;
import engine.strata.common.config.ConfigOption;
import engine.strata.common.network.transport.SocketListener;

import java.nio.file.Path;

// ===============================================================
// ServerConfig
// ===============================================================

/**
 * What a dedicated server reads before it opens anything: where to listen, which world,
 * and the seed to make it with if it does not exist yet.
 *
 * <p>A declaration rather than a parser. Reading, falling back on a bad value, writing the
 * commented defaults on a first run and keeping keys this build does not know all belong
 * to {@link Config}, and were written here once before there was anywhere else to put
 * them.
 *
 * @param host      the interface to bind.
 * @param port      the port to listen on.
 * @param worldName the world to open, which is also its folder under saves.
 * @param seed      the seed to generate with if that world is new.
 */
public record ServerConfig(String host, int port, String worldName, long seed) {

    /** File name under the instance's configs directory. */
    public static final String FILE_NAME = "server.properties";

    /**
     * The loopback, for the reason {@code SocketListener} binds it: listening on every
     * interface is a decision about exposure, and it belongs to whoever runs the process
     * rather than to a default they never saw.
     */
    public static final String DEFAULT_HOST = "127.0.0.1";

    /**
     * Adjacent to the number everyone recognises, and deliberately not it &mdash; a machine
     * already running another game server should not have to resolve a clash to try this
     * one.
     */
    public static final int DEFAULT_PORT = 25566;

    public static final String DEFAULT_WORLD = "World";

    private static final String HEADER = """
            StrataEngine dedicated server.""";

    private static final ConfigOption<String> HOST = ConfigOption.ofString("host", DEFAULT_HOST,
            "The interface to bind. 0.0.0.0 listens on all of them, which exposes this\n"
                    + "server to every network this machine is on.");

    private static final ConfigOption<Integer> PORT = ConfigOption.ofInt("port", DEFAULT_PORT,
            "The port to listen on.");

    private static final ConfigOption<String> WORLD = ConfigOption.ofString("world", DEFAULT_WORLD,
            "The world to open, and the folder it lives in under saves/.");

    /**
     * Taken as a number when it is one and hashed when it is not, so a world named in
     * words is the same world every time. Left blank it is not zero &mdash; see
     * {@link #load}.
     */
    private static final ConfigOption<Long> SEED = ConfigOption.of("seed", 0L,
            "The seed to generate that world with, used only if it does not exist yet.\n"
                    + "Left blank, a new world gets a random one and then remembers it.\n"
                    + "Words work too, and mean the same world every time.",
            text -> {
                try {
                    return Long.parseLong(text);
                } catch (NumberFormatException words) {
                    return (long) text.hashCode();
                }
            },
            String::valueOf);

    // ===============================================================
    // Loading
    // ===============================================================

    /**
     * Reads the config, writing the default file first if there is none.
     *
     * <p>A blank seed asks for a random world rather than for world zero, which is why it
     * asks whether the key was set rather than comparing against the default.
     *
     * @param file the properties file, normally {@code configs/server.properties}.
     */
    public static ServerConfig load(Path file) {
        Config config = Config.at(Identifier.ofEngine("server"), file, HEADER);
        config.declare(HOST);
        config.declare(PORT);
        config.declare(WORLD);
        config.declare(SEED);
        config.load();

        return new ServerConfig(
                config.get(HOST),
                config.get(PORT),
                config.get(WORLD),
                config.isSet(SEED) ? config.get(SEED) : System.currentTimeMillis());
    }

    /** @return the config a first run gets, and the fallback when a file cannot be read. */
    public static ServerConfig defaults() {
        return new ServerConfig(DEFAULT_HOST, DEFAULT_PORT, DEFAULT_WORLD,
                System.currentTimeMillis());
    }
}
