package engine.strata.loader.plugin;

import engine.strata.api.plugin.EntrypointHandle;
import engine.strata.api.plugin.PluginInfo;
import engine.strata.api.plugin.Plugins;
import engine.strata.api.registry.Identifier;
import engine.strata.loader.StrataBootException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an addon can ask about what else is loaded.
 *
 * <p>The question this API exists to answer is the soft dependency: is that other addon
 * here, and if not, carry on without it. Everything else here is in service of that.
 */
class PluginQueryTest {

    /** An extension point an addon might declare for other addons to implement. */
    public interface Greeter {
        String greet();
    }

    /** What another addon would name under that key. */
    public static final class LoudGreeter implements Greeter {
        @Override
        public String greet() {
            return "hello";
        }
    }

    /*
     * Installed once for the class, because publishing what is loaded is a one-way
     * switch: a second install is the defect it refuses, not a fixture being rebuilt.
     * The JVM is forked per test class, so the switch does not leak past it.
     */
    private static LoadedPlugins loaded;

    @BeforeAll
    static void resolve() {
        loaded = resolveTwoPlugins();
        Plugins.install(loaded);
    }

    private static LoadedPlugins resolveTwoPlugins() {
        return new LoadedPlugins(
                List.of(plugin("""
                        {
                          "id": "example:main",
                          "name": "Example",
                          "version": "1.2.3",
                          "authors": [ "Ada" ],
                          "custom": { "tier": "gold" },
                          "entrypoints": {
                            "example:greeters": [
                              "engine.strata.loader.plugin.PluginQueryTest$LoudGreeter"
                            ]
                          }
                        }
                        """),
                        plugin("""
                        { "id": "other:main", "version": "0.1.0" }
                        """)),
                true,
                PluginQueryTest.class.getClassLoader());
    }

    private static PluginContainer plugin(String descriptor) {
        return new PluginContainer(
                PluginMeta.parse(new StringReader(descriptor), "test.plugin.json"),
                Path.of("nothing.jar"));
    }

    @Test
    void aSoftDependencyIsExpressible() {
        assertTrue(Plugins.isLoaded(Identifier.of("other:main")));
        assertFalse(Plugins.isLoaded(Identifier.of("absent:main")));
        assertTrue(Plugins.find(Identifier.of("absent:main")).isEmpty(),
                "an absent plugin must be an empty Optional, not a throw - the whole point"
                        + " is that asking about something that is not there is normal");
    }

    @Test
    void metadataSurvivesTheTripFromTheDescriptor() {
        PluginInfo info = Plugins.find(Identifier.of("example:main")).orElseThrow();

        assertEquals("Example", info.name());
        assertEquals(1, info.version().major());
        assertEquals(2, info.version().minor());
        assertEquals(3, info.version().patch());
        assertEquals(List.of("Ada"), info.authors());
        assertEquals("gold", info.custom().getString("tier"));
        assertFalse(info.builtin());
    }

    @Test
    void everythingLoadedIsListedInLoadOrder() {
        assertEquals(
                List.of(Identifier.of("example:main"), Identifier.of("other:main")),
                Plugins.all().stream().map(PluginInfo::id).toList());
    }

    @Test
    void developmentModeIsReported() {
        assertTrue(Plugins.isDevelopment());
    }

    @Test
    void anAddonCanDeclareItsOwnEntrypointKey() {
        List<EntrypointHandle<Greeter>> greeters =
                Plugins.entrypoints("example:greeters", Greeter.class);

        assertEquals(1, greeters.size());
        assertEquals("hello", greeters.getFirst().instance().greet());
        assertEquals(Identifier.of("example:main"), greeters.getFirst().provider().id());
    }

    @Test
    void instancesAreBuiltOnceSoTwoCallersRegisterAgainstTheSameObject() {
        assertSame(Plugins.entrypoints("example:greeters", Greeter.class).getFirst().instance(),
                Plugins.entrypoints("example:greeters", Greeter.class).getFirst().instance());
    }

    @Test
    void anUnknownKeyIsEmptyRatherThanAFailure() {
        assertTrue(Plugins.entrypoints("example:nothing", Greeter.class).isEmpty());
    }

    @Test
    void askingForTheWrongTypeIsRefusedWhetherOrNotTheKeyWasAlreadyResolved() {
        /* Cold: the class is constructed and found not to implement what was asked for. */
        LoadedPlugins cold = resolveTwoPlugins();
        StrataBootException onConstruction = assertThrows(StrataBootException.class,
                () -> cold.entrypoints("example:greeters", Runnable.class));
        assertTrue(onConstruction.getMessage().contains("does not implement"),
                onConstruction.getMessage());

        /* Warm: the instances already exist, and the mismatch is with what they are. */
        LoadedPlugins warm = resolveTwoPlugins();
        warm.entrypoints("example:greeters", Greeter.class);
        StrataBootException onCache = assertThrows(StrataBootException.class,
                () -> warm.entrypoints("example:greeters", Runnable.class));
        assertTrue(onCache.getMessage().contains("One key names one type"),
                onCache.getMessage());
    }
}
