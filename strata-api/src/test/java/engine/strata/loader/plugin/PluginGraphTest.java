package engine.strata.loader.plugin;

import engine.strata.loader.StrataBootException;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What each kind of declaration costs, and what decides load order.
 *
 * <p>Only {@code depends} existed before, so every other relationship between two addons
 * had to be squeezed into it or left unsaid. These are the four outcomes that separate
 * them: wanted and absent, wanted and out of range, unwanted and present, and a
 * preference about order that must never outrank a requirement.
 */
class PluginGraphTest {

    private static PluginContainer plugin(String descriptor) {
        return new PluginContainer(
                PluginMeta.parse(new StringReader(descriptor), "test.plugin.json"),
                Path.of("nothing.jar"));
    }

    private static List<String> order(PluginContainer... plugins) {
        return PluginGraph.resolve(List.of(plugins), List.of())
                .topologicalOrder().stream()
                .map(p -> p.id().toString())
                .toList();
    }

    @Test
    void aDependencyStillDecidesOrderAndIsStillFatalWhenAbsent() {
        assertEquals(
                List.of("base:main", "addon:main"),
                order(plugin("""
                        { "id": "addon:main", "version": "1.0.0",
                          "depends": { "base:main": ">=1.0.0" } }
                        """),
                        plugin("""
                        { "id": "base:main", "version": "1.0.0" }
                        """)));

        StrataBootException missing = assertThrows(StrataBootException.class,
                () -> order(plugin("""
                        { "id": "addon:main", "version": "1.0.0",
                          "depends": { "base:main": ">=1.0.0" } }
                        """)));
        assertTrue(missing.getMessage().contains("not installed"), missing.getMessage());
    }

    @Test
    void breaksHaltsTheBootWhenTheIncompatibleVersionIsPresent() {
        StrataBootException broken = assertThrows(StrataBootException.class,
                () -> order(plugin("""
                        { "id": "addon:main", "version": "1.0.0",
                          "breaks": { "old:main": "<2.0.0" } }
                        """),
                        plugin("""
                        { "id": "old:main", "version": "1.4.0" }
                        """)));

        assertTrue(broken.getMessage().contains("old:main"), broken.getMessage());
        assertTrue(broken.getMessage().contains("cannot run together"), broken.getMessage());
    }

    @Test
    void breaksIsSilentWhenTheInstalledVersionIsOutsideTheStatedRange() {
        /* The declaration is about versions, not about the addon's existence. */
        assertEquals(2, order(plugin("""
                { "id": "addon:main", "version": "1.0.0",
                  "breaks": { "old:main": "<2.0.0" } }
                """),
                plugin("""
                { "id": "old:main", "version": "2.1.0" }
                """)).size());
    }

    @Test
    void aRecommendationThatIsNotMetIsNotFatal() {
        assertEquals(
                List.of("addon:main"),
                order(plugin("""
                        { "id": "addon:main", "version": "1.0.0",
                          "recommends": { "nice:main": "*" },
                          "suggests":   { "other:main": "*" },
                          "conflicts":  { "grumpy:main": "*" } }
                        """)));
    }

    @Test
    void aRecommendationThatIsMetDecidesOrderLikeADependency() {
        assertEquals(
                List.of("nice:main", "addon:main"),
                order(plugin("""
                        { "id": "addon:main", "version": "1.0.0",
                          "recommends": { "nice:main": "*" } }
                        """),
                        plugin("""
                        { "id": "nice:main", "version": "1.0.0" }
                        """)));
    }

    @Test
    void aRecommendationNeverOutranksARequirementItDisagreesWith() {
        /*
         * addon recommends base first; base requires addon first. The requirement wins
         * and the preference is dropped, because the alternative is refusing to boot an
         * installation that is perfectly satisfiable.
         */
        assertEquals(
                List.of("addon:main", "base:main"),
                order(plugin("""
                        { "id": "addon:main", "version": "1.0.0",
                          "recommends": { "base:main": "*" } }
                        """),
                        plugin("""
                        { "id": "base:main", "version": "1.0.0",
                          "depends": { "addon:main": "*" } }
                        """)));
    }

    @Test
    void aCycleOfRequirementsIsStillFatal() {
        StrataBootException cycle = assertThrows(StrataBootException.class,
                () -> order(plugin("""
                        { "id": "a:main", "version": "1.0.0", "depends": { "b:main": "*" } }
                        """),
                        plugin("""
                        { "id": "b:main", "version": "1.0.0", "depends": { "a:main": "*" } }
                        """)));

        assertTrue(cycle.getMessage().contains("Cyclic"), cycle.getMessage());
    }
}
