package engine.strata.loader.mixin;

import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;
import engine.strata.loader.classloader.KnotClassLoader;
import engine.strata.loader.plugin.PluginContainer;
import engine.strata.loader.plugin.PluginMeta;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared half of the mixin tests: a jarred plugin holding {@code probe.Target} and a
 * mixin against it, loaded through the engine's own Knot loader.
 *
 * <p>The jar is built by the {@code mixinProbeJar} task and located by system property
 * rather than by classpath, because a probe class reachable from the test classpath could
 * be answered by a loader that never ran a transformer.
 */
final class MixinProbe {

    static final String CONFIG = "probe.mixins.json";
    static final String TARGET = "probe.Target";

    private static final String JAR_PROPERTY = "strata.test.mixinProbeJar";

    private MixinProbe() {
    }

    static Path jar() {
        String path = System.getProperty(JAR_PROPERTY);
        assertTrue(path != null && !path.isBlank(),
                "System property '" + JAR_PROPERTY + "' is unset; the test task must "
                        + "publish the mixin probe jar's path.");
        Path jar = Path.of(path);
        assertTrue(Files.exists(jar), "Mixin probe jar is missing: " + jar);
        return jar;
    }

    /**
     * Builds the Knot loader over the probe jar and makes it the context loader, which is
     * how the Mixin service finds it — Mixin constructs the service reflectively, so it
     * cannot be handed anything.
     */
    static KnotClassLoader knot() {
        KnotClassLoader knot = new KnotClassLoader(MixinProbe.class.getClassLoader());
        knot.addJar(jar());
        Thread.currentThread().setContextClassLoader(knot);
        return knot;
    }

    /** A plugin declaring the given mixin configs and nothing else. */
    static PluginContainer plugin(List<String> configs) {
        PluginMeta meta = new PluginMeta(
                Identifier.of("probe:main"),
                "Mixin Probe",
                "1.0.0",
                "Target and mixin for the mixin tests.",
                List.of(),
                configs,
                null,
                Map.of(),
                "",
                List.of(),
                "",
                Map.of(),
                "",
                DataContainer.create());
        return new PluginContainer(meta, jar());
    }

    /** Loads {@code probe.Target} through the Knot loader and calls {@code greet()}. */
    static String greet(KnotClassLoader knot) throws Exception {
        return greet(knot, TARGET);
    }

    /** The same, for a probe class other than the default target. */
    static String greet(KnotClassLoader knot, String className) throws Exception {
        Class<?> target = knot.loadClass(className);
        Object instance = target.getDeclaredConstructor().newInstance();
        return (String) target.getMethod("greet").invoke(instance);
    }
}
