package engine.strata.api.data.schema;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataJson;
import engine.strata.api.registry.Identifier;
import engine.strata.api.version.FormatVersion;
import org.junit.jupiter.api.Test;

import java.io.StringReader;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a schema checks, what it fills in, and what it can say about itself.
 *
 * <p>The three are one thing in use: a reader hands a container to a schema, and either
 * gets back one it can read field by field with no {@code has} checks, or a message naming
 * every problem in the file at once.
 */
class DataSchemaTest {

    private static final FormatVersion FORMAT = FormatVersion.register(
            Identifier.of("test:schema_format"), "test.json", 2, 1,
            FormatVersion.Scope.ASSET);

    private static final DataSchema TEXTURE = DataSchema.of("texture")
            .name("path")
            .whole("width", 0)
            .flag("translucent", false)
            .number("scale", 1.0)
            .build();

    private static final DataSchema SKIN = DataSchema.of("skin")
            .version(FORMAT)
            .text("id", "")
            .map("textures", TEXTURE)
            .build();

    private static DataContainer parse(String json) {
        return DataJson.parse(new StringReader(json), "test.json");
    }

    private static DataContainer read(DataSchema schema, String json) {
        return schema.read(parse(json), "test.json");
    }

    // ===============================================================
    // Filling in what a file leaves out
    // ===============================================================

    @Test
    void anAbsentOptionalFieldArrivesAsItsFallback() {
        DataContainer texture = read(TEXTURE, """
                { "path": "strata:textures/blocks/stone" }
                """);

        assertEquals(0, texture.getInt("width"));
        assertEquals(false, texture.getBoolean("translucent"));
        assertEquals(1.0, texture.getDouble("scale"));
    }

    @Test
    void fallbacksReachNestedEntriesToo() {
        DataContainer skin = read(SKIN, """
                {
                  "textures": {
                    "skin.png": { "path": "strata:textures/entities/skin" }
                  }
                }
                """);

        assertEquals("", skin.getString("id"));
        assertEquals(0, skin.getCompound("textures").getCompound("skin.png").getInt("width"));
    }

    @Test
    void whatTheFileDoesSayIsLeftAlone() {
        DataContainer texture = read(TEXTURE, """
                { "path": "strata:textures/blocks/ice", "width": 64, "translucent": true }
                """);

        assertEquals(64, texture.getInt("width"));
        assertEquals(true, texture.getBoolean("translucent"));
    }

    // ===============================================================
    // What it refuses
    // ===============================================================

    @Test
    void aMissingRequiredFieldNamesItselfAndWhatItWanted() {
        DataFormatException thrown = assertThrows(DataFormatException.class,
                () -> read(TEXTURE, "{ \"width\": 64 }"));

        assertTrue(thrown.getMessage().contains("path"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("an identifier"), thrown.getMessage());
    }

    @Test
    void everyProblemInAFileIsReportedAtOnce() {
        /*
         * The reason for collecting rather than failing on the first: a file with four
         * mistakes should be fixed once, not opened four times.
         */
        DataFormatException thrown = assertThrows(DataFormatException.class,
                () -> read(TEXTURE, """
                        { "width": "wide", "translucent": "yes", "scale": "big" }
                        """));

        String message = thrown.getMessage();
        assertTrue(message.contains("path"), message);
        assertTrue(message.contains("width"), message);
        assertTrue(message.contains("translucent"), message);
        assertTrue(message.contains("scale"), message);
    }

    @Test
    void aNameThatIsNotAnIdentifierIsCaughtWhereItIsWrittenRatherThanWhereItIsUsed() {
        DataFormatException thrown = assertThrows(DataFormatException.class,
                () -> read(TEXTURE, "{ \"path\": \"not an identifier\" }"));

        assertTrue(thrown.getMessage().contains("namespace:path"), thrown.getMessage());
    }

    @Test
    void aDecimalWhereAWholeNumberBelongsIsRefused() {
        assertTrue(assertThrows(DataFormatException.class,
                () -> read(TEXTURE, """
                        { "path": "strata:t", "width": 2.5 }
                        """))
                .getMessage().contains("a whole number"));
    }

    @Test
    void aWholeNumberWhereANumberBelongsIsFine() {
        assertEquals(2.0, read(TEXTURE, """
                { "path": "strata:t", "scale": 2 }
                """).getDouble("scale"));
    }

    @Test
    void aNestedProblemIsNamedByItsFullPath() {
        DataFormatException thrown = assertThrows(DataFormatException.class, () -> read(SKIN, """
                { "textures": { "skin.png": { "width": 64 } } }
                """));

        assertTrue(thrown.getMessage().contains("textures.skin.png.path"), thrown.getMessage());
    }

    @Test
    void anEntryOfAMapThatIsNotAnObjectIsRefused() {
        assertTrue(assertThrows(DataFormatException.class, () -> read(SKIN, """
                { "textures": { "skin.png": "strata:textures/skin" } }
                """)).getMessage().contains("expected an object"));
    }

    // ===============================================================
    // Versions
    // ===============================================================

    @Test
    void aVersionThisBuildCannotReadIsRefusedWithTheRemedy() {
        DataFormatException thrown = assertThrows(DataFormatException.class, () -> read(SKIN, """
                { "format_version": 99, "textures": {} }
                """));

        assertTrue(thrown.getMessage().contains("newer build"), thrown.getMessage());
    }

    @Test
    void anOlderButReadableVersionIsAccepted() {
        assertEquals(1, read(SKIN, """
                { "format_version": 1, "textures": {} }
                """).getInt("format_version"));
    }

    @Test
    void aFileWithNoVersionIsReadAsCurrent() {
        /* Every asset shipped with the engine predates its own version field. */
        assertTrue(read(SKIN, "{ \"textures\": {} }").contains("textures"));
    }

    // ===============================================================
    // What a schema can say about itself
    // ===============================================================

    @Test
    void aSchemaCanBeAskedWhatItHolds() {
        assertEquals(Set.of("id", "textures"), SKIN.fieldNames());
        assertEquals(DataKind.NAME, TEXTURE.field("path").kind());
        assertTrue(TEXTURE.field("path").required());
        assertEquals(FORMAT, SKIN.version());
    }

    @Test
    void aKeyTheSchemaDoesNotNameIsKeptAndCanBeAskedAbout() {
        /*
         * Kept, because a file written for a newer build should still be readable by an
         * older one - that is what format_version judges. Askable, because a typo that
         * silently does nothing is the failure this whole area exists to stop.
         */
        DataContainer texture = read(TEXTURE, """
                { "path": "strata:t", "trnaslucent": true }
                """);

        assertEquals(true, texture.getBoolean("trnaslucent"));
        assertEquals(Set.of("trnaslucent"), TEXTURE.unknown(texture));
    }

    @Test
    void declaringOneFieldTwiceIsAMistakeInTheSchemaItself() {
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DataSchema.of("twice").text("a").text("a", "b").build())
                .getMessage().contains("twice"));
    }

    @Test
    void theVersionFieldCannotAlsoBeDeclaredAsAField() {
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> DataSchema.of("clash").whole("format_version", 1).build())
                .getMessage().contains("version(FormatVersion)"));
    }
}
