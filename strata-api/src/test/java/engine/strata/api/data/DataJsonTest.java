package engine.strata.api.data;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one place JSON is parsed, and what it does with the two things JSON can express that
 * a container cannot.
 */
class DataJsonTest {

    private static DataContainer parse(String json) {
        return DataJson.parse(new StringReader(json), "test.json");
    }

    @Test
    void anObjectBecomesAContainer() {
        DataContainer data = parse("""
                {
                  "name": "grass",
                  "roughness": 0.9,
                  "translucent": false,
                  "nested": { "deep": "yes" }
                }
                """);

        assertEquals("grass", data.getString("name"));
        assertEquals(0.9, data.getDouble("roughness"));
        assertEquals(false, data.getBoolean("translucent"));
        assertEquals("yes", data.getCompound("nested").getString("deep"));
    }

    @Test
    void aWholeNumberStaysWhole() {
        /*
         * A width of 128 read back as 128.0 would make every reader ask for a double and
         * cast, which is the sort of thing that is wrong once and then copied everywhere.
         */
        DataContainer data = parse("""
                { "width": 128, "roughness": 0.85, "huge": 4294967296 }
                """);

        assertEquals(128, data.getInt("width"));
        assertEquals(DataType.INT, data.typeOf("width"));
        assertEquals(DataType.DOUBLE, data.typeOf("roughness"));
        assertEquals(4294967296L, data.getLong("huge"));
    }

    @Test
    void aListOfNumbersWithADecimalInItIsAllDecimal() {
        /* [0, 22.5, 0] is a rotation, not two types. */
        DataList rotation = parse("""
                { "rotation": [ 0, 22.5, 0 ] }
                """).getList("rotation");

        assertEquals(DataType.DOUBLE, rotation.elementType());
        assertEquals(22.5, rotation.getDouble(1));
    }

    @Test
    void aGenuinelyMixedListNamesTheKeyAndTheEntry() {
        DataFormatException thrown = assertThrows(DataFormatException.class, () -> parse("""
                { "mixed": [ "a", 2 ] }
                """));

        assertTrue(thrown.getMessage().contains("mixed"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("entry 1"), thrown.getMessage());
    }

    @Test
    void nullIsRefusedBecauseAContainerCannotHoldOne() {
        DataFormatException thrown = assertThrows(DataFormatException.class, () -> parse("""
                { "path": null }
                """));

        assertTrue(thrown.getMessage().contains("leave the key out"), thrown.getMessage());
    }

    @Test
    void aNestedPathIsNamedInFull() {
        DataFormatException thrown = assertThrows(DataFormatException.class, () -> parse("""
                { "textures": { "skin": { "path": null } } }
                """));

        assertTrue(thrown.getMessage().contains("textures.skin.path"), thrown.getMessage());
    }

    @Test
    void textThatIsNotJsonSaysSoRatherThanFailingSomewhereElse() {
        DataFormatException thrown = assertThrows(DataFormatException.class,
                () -> parse("this is not json"));

        assertTrue(thrown.getMessage().contains("test.json"), thrown.getMessage());
    }

    @Test
    void anArrayAtTheTopLevelIsRefused() {
        assertTrue(assertThrows(DataFormatException.class, () -> parse("[ 1, 2 ]"))
                .getMessage().contains("outermost value is always an object"));
    }

    @Test
    void aStreamIsReadAndClosed() {
        ByteArrayInputStream stream = new ByteArrayInputStream(
                "{ \"id\": \"strata:stone\" }".getBytes(StandardCharsets.UTF_8));

        assertEquals("strata:stone", DataJson.parse(stream, "stone.json").getString("id"));
    }
}
