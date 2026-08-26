package engine.strata.loader.plugin;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataList;
import engine.strata.api.data.DataType;
import engine.strata.loader.StrataBootException;
import org.junit.jupiter.api.Test;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a descriptor may say, and what happens when it says something this build cannot
 * act on.
 */
class PluginMetaTest {

    private static PluginMeta parse(String json) {
        return PluginMeta.parse(new StringReader(json), "test.plugin.json");
    }

    @Test
    void metadataIsReadBack() {
        PluginMeta meta = parse("""
                {
                  "schema_version": 1,
                  "id": "example:main",
                  "name": "Example",
                  "version": "1.2.3",
                  "authors": [ "Ada", "Grace" ],
                  "license": "MIT",
                  "contact": { "homepage": "https://example.com" },
                  "icon": "assets/example/icon.png"
                }
                """);

        assertEquals("Example", meta.name());
        assertEquals(java.util.List.of("Ada", "Grace"), meta.authors());
        assertEquals("MIT", meta.license());
        assertEquals("https://example.com", meta.contact().get("homepage"));
        assertEquals("assets/example/icon.png", meta.icon());
    }

    @Test
    void anAbsentSchemaVersionIsTheOneBeforeStamping() {
        /* Every descriptor written before the field existed carries none. */
        assertEquals("example:main", parse("""
                { "id": "example:main" }
                """).id());
    }

    @Test
    void aSchemaVersionThisBuildCannotReadNamesTheRemedy() {
        StrataBootException thrown = assertThrows(StrataBootException.class, () -> parse("""
                { "schema_version": 99, "id": "example:main" }
                """));

        assertTrue(thrown.getMessage().contains("schema_version 99"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("Update the engine"), thrown.getMessage());
    }

    @Test
    void aVersionThatIsNotOneFailsAtTheDescriptorRatherThanLaterAtAComparison() {
        StrataBootException thrown = assertThrows(StrataBootException.class, () -> parse("""
                { "id": "example:main", "version": "banana" }
                """));

        assertTrue(thrown.getMessage().contains("test.plugin.json"), thrown.getMessage());
    }

    @Test
    void customValuesBecomeADataContainer() {
        DataContainer custom = parse("""
                {
                  "id": "example:main",
                  "custom": {
                    "greeting": "hello",
                    "enabled": true,
                    "limit": 7,
                    "nested": { "deep": "yes" },
                    "names": [ "a", "b" ]
                  }
                }
                """).custom();

        assertEquals("hello", custom.getString("greeting"));
        assertTrue(custom.getBoolean("enabled"));
        assertEquals(7.0, custom.getDouble("limit"));
        assertEquals("yes", custom.getCompound("nested").getString("deep"));

        DataList names = custom.getList("names");
        assertEquals(DataType.STRING, names.elementType());
        assertEquals(2, names.size());
    }

    @Test
    void anAddonWithNoCustomBlockGetsAnEmptyOne() {
        assertTrue(parse("""
                { "id": "example:main" }
                """).custom().isEmpty());
    }

    @Test
    void aMixedArrayIsRefusedByNameRatherThanFlattened() {
        StrataBootException thrown = assertThrows(StrataBootException.class, () -> parse("""
                { "id": "example:main", "custom": { "mixed": [ 1, "two" ] } }
                """));

        assertTrue(thrown.getMessage().contains("'custom' block"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("mixed"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("more than one type"), thrown.getMessage());
    }
}
