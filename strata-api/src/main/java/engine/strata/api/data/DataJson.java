package engine.strata.api.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

// ===============================================================
// DataJson
// ===============================================================

/**
 * Reads authored JSON into a {@link DataContainer}.
 *
 * <p>This is the only place in the engine that parses JSON. Every reader used to do it
 * itself, with its own idea of what a missing field meant and its own way of complaining,
 * and the result was five formats that behaved differently for no reason anybody had
 * chosen.
 *
 * <p>The point of landing in a {@code DataContainer} rather than handing back a JSON tree
 * is that the container is what the rest of the engine already speaks: the save files, the
 * network codecs and the block data all use it. A loader written against it does not know
 * or care that the file on disk was JSON, which is what makes another authored syntax a
 * front end rather than a migration.
 *
 * <h2>What JSON has that a container does not</h2>
 *
 * <p>A {@link DataList} holds one type, so its elements carry no per-element tag. A mixed
 * array is therefore refused by name rather than flattened into strings, because silently
 * changing the type of somebody's data is worse than telling them which key to fix.
 *
 * <p>{@code null} is refused for the same reason: a container distinguishes an absent key
 * from a present one, and a key present but null is a third state nothing downstream can
 * express.
 *
 * <p>Numbers are stored as whole numbers when they are whole, so a width of {@code 128}
 * can be read back with {@code getInt} rather than arriving as {@code 128.0}.
 */
public final class DataJson {

    private DataJson() {
    }

    /**
     * Reads one JSON object from a stream, closing it.
     *
     * @param stream the file's bytes.
     * @param source the file's name, quoted in any failure.
     * @return the parsed container.
     * @throws DataFormatException if the text is not a JSON object, or holds something a
     *                             container cannot express.
     */
    public static DataContainer parse(InputStream stream, String source) {
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return parse(reader, source);
        } catch (IOException e) {
            throw new DataFormatException(source, "could not be read", e);
        }
    }

    /**
     * Reads one JSON object.
     *
     * @param reader an open reader over the text; the caller closes it.
     * @param source the file's name, quoted in any failure.
     * @return the parsed container.
     * @throws DataFormatException if the text is not a JSON object, or holds something a
     *                             container cannot express.
     */
    public static DataContainer parse(Reader reader, String source) {
        JsonElement root;
        try {
            root = JsonParser.parseReader(reader);
        } catch (RuntimeException notJson) {
            throw new DataFormatException(source, "is not valid JSON", notJson);
        }
        if (!root.isJsonObject()) {
            throw new DataFormatException(source,
                    "is not a JSON object; a data file's outermost value is always an object");
        }
        return toContainer(root.getAsJsonObject(), source, "");
    }

    // ===============================================================
    // Conversion
    // ===============================================================

    private static DataContainer toContainer(JsonObject obj, String source, String path) {
        DataContainer container = DataContainer.create();
        for (String key : obj.keySet()) {
            if (DataContainer.isReserved(key)) {
                throw new DataFormatException(source,
                        "uses the key '" + at(path, key) + "', which the data format "
                        + "reserves for itself");
            }
            put(container, key, obj.get(key), source, at(path, key));
        }
        return container;
    }

    private static void put(DataContainer into, String key, JsonElement value,
                            String source, String path) {
        if (value.isJsonObject()) {
            into.putCompound(key, toContainer(value.getAsJsonObject(), source, path));
            return;
        }
        if (value.isJsonArray()) {
            into.putList(key, toList(value.getAsJsonArray(), source, path));
            return;
        }
        JsonPrimitive primitive = requirePrimitive(value, source, path);
        if (primitive.isBoolean()) {
            into.putBoolean(key, primitive.getAsBoolean());
        } else if (primitive.isNumber()) {
            putNumber(into, key, primitive);
        } else {
            into.putString(key, primitive.getAsString());
        }
    }

    private static void putNumber(DataContainer into, String key, JsonPrimitive primitive) {
        double value = primitive.getAsDouble();
        if (value != Math.rint(value) || Double.isInfinite(value)) {
            into.putDouble(key, value);
        } else if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
            into.putInt(key, (int) value);
        } else {
            into.putLong(key, (long) value);
        }
    }

    private static DataList toList(JsonArray array, String source, String path) {
        if (array.isEmpty()) {
            return DataList.of(DataType.STRING);
        }

        DataType elementType = typeOf(array.get(0), source, path);
        for (int i = 1; i < array.size(); i++) {
            DataType next = typeOf(array.get(i), source, path + "[" + i + "]");
            DataType agreed = reconcile(elementType, next);
            if (agreed == null) {
                throw new DataFormatException(source,
                        "has '" + path + "' holding more than one type: entry " + i
                        + " is " + describe(next) + " where the first is "
                        + describe(elementType) + ". A list holds one type, so its "
                        + "elements carry no per-element tag");
            }
            elementType = agreed;
        }

        DataList list = DataList.of(elementType);
        for (int i = 0; i < array.size(); i++) {
            JsonElement element = array.get(i);
            String at = path + "[" + i + "]";
            list.add(switch (elementType) {
                case COMPOUND -> toContainer(element.getAsJsonObject(), source, at);
                case LIST     -> toList(element.getAsJsonArray(), source, at);
                case BOOL     -> element.getAsBoolean();
                case DOUBLE   -> element.getAsDouble();
                case INT      -> element.getAsInt();
                default       -> element.getAsString();
            });
        }
        return list;
    }

    private static DataType typeOf(JsonElement element, String source, String path) {
        if (element.isJsonObject()) {
            return DataType.COMPOUND;
        }
        if (element.isJsonArray()) {
            return DataType.LIST;
        }
        JsonPrimitive primitive = requirePrimitive(element, source, path);
        if (primitive.isBoolean()) {
            return DataType.BOOL;
        }
        if (!primitive.isNumber()) {
            return DataType.STRING;
        }
        double value = primitive.getAsDouble();
        boolean whole = value == Math.rint(value) && !Double.isInfinite(value)
                && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
        return whole ? DataType.INT : DataType.DOUBLE;
    }

    /**
     * The one type two elements can both be, or {@code null} if there is none.
     *
     * <p>{@code [0, 22.5, 0]} is a rotation, not two types, so a list with any decimal in
     * it is decimal throughout. JSON does not distinguish the two and neither should a
     * complaint about somebody's file.
     */
    private static DataType reconcile(DataType first, DataType next) {
        if (first == next) {
            return first;
        }
        boolean numeric = (first == DataType.INT || first == DataType.DOUBLE)
                && (next == DataType.INT || next == DataType.DOUBLE);
        return numeric ? DataType.DOUBLE : null;
    }

    private static JsonPrimitive requirePrimitive(JsonElement element, String source, String path) {
        if (!element.isJsonPrimitive()) {
            throw new DataFormatException(source,
                    "has '" + path + "' set to null; leave the key out instead");
        }
        return element.getAsJsonPrimitive();
    }

    private static String at(String path, String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    private static String describe(DataType type) {
        return switch (type) {
            case COMPOUND -> "an object";
            case LIST     -> "a list";
            case BOOL     -> "true or false";
            case STRING   -> "text";
            case INT, LONG, SHORT, BYTE -> "a whole number";
            default       -> "a number";
        };
    }
}
