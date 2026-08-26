package engine.strata.api.data;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

// ===============================================================
// DataCodec
// ===============================================================

/**
 * Converts one type to and from a {@link DataContainer}, so anything can be stored
 * without teaching the format about it.
 *
 * <p>The format deliberately knows about numbers, strings and structure and nothing
 * else. A vector, an item stack, a building &mdash; none of those are wire types,
 * and adding a wire type per game concept would mean every new gameplay type
 * required a format change, a version bump, and a migration for every world already
 * written. A codec instead expresses the type in terms the format already has:
 *
 * <pre>{@code
 * public static final DataCodec<Vec3> CODEC = DataCodec.of(
 *         (vec, out) -> out.putDouble("x", vec.x())
 *                          .putDouble("y", vec.y())
 *                          .putDouble("z", vec.z()),
 *         in -> new Vec3(in.getDouble("x"), in.getDouble("y"), in.getDouble("z")));
 * }</pre>
 *
 * <h2>Codecs compose</h2>
 *
 * <p>A codec writes into a nested compound, and a nested compound is just another
 * value, so codecs nest to any depth with no special support:
 *
 * <pre>{@code
 * public static final DataCodec<Building> CODEC = DataCodec.of(
 *         (building, out) -> out.put("origin", Vec3.CODEC, building.origin())
 *                               .putList("corners", Vec3.CODEC, building.corners())
 *                               .putString("name", building.name()),
 *         in -> new Building(in.get("origin", Vec3.CODEC),
 *                            in.getList("corners", Vec3.CODEC),
 *                            in.getString("name")));
 * }</pre>
 *
 * <h2>What a compound costs</h2>
 *
 * <p>Wrapping a small type in a compound sounds expensive and is not, because the
 * field names are interned once per container rather than once per value. A
 * {@code Vec3} is twenty-four bytes of payload and seven of structure &mdash; three
 * entry headers, three atom indices, a terminator &mdash; whatever the number of
 * vectors stored, and the repeated structure is exactly what the compressor is
 * good at. There is therefore no reason to reach for a packed
 * {@link DataType#BYTES} form until a profile says otherwise, and a codec that does
 * is free to, since nothing inspects those bytes.
 *
 * <h2>Versioning</h2>
 *
 * <p>A codec that declares a non-zero {@link #version()} has it written into every
 * container it produces, under a reserved key. A decoder can then tell which shape
 * it is looking at and upgrade rather than misread &mdash; the hook the migration
 * chain builds on. A codec whose shape has never changed leaves it at zero and
 * spends no bytes.
 *
 * @param <T> the type converted.
 */
public interface DataCodec<T> {

    /**
     * Writes a value's fields into a container.
     *
     * @param value  the value to store.
     * @param target a fresh container to write into.
     */
    void encode(T value, DataContainer target);

    /**
     * Rebuilds a value from a container.
     *
     * @param source the container previously written by {@link #encode}.
     * @return the reconstructed value.
     */
    T decode(DataContainer source);

    /**
     * @return this codec's shape version, or {@code 0} if the shape has never
     *         changed. A non-zero version is recorded in every container produced,
     *         so a later build can recognise older data instead of misreading it.
     */
    default int version() {
        return 0;
    }

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * Builds a codec from a writer and a reader.
     *
     * @param encoder writes a value's fields into a container.
     * @param decoder rebuilds a value from a container.
     * @param <T>     the type converted.
     * @return the codec.
     */
    static <T> DataCodec<T> of(BiConsumer<T, DataContainer> encoder,
                               Function<DataContainer, T> decoder) {
        return of(0, encoder, decoder);
    }

    /**
     * Builds a codec that stamps its output with a shape version.
     *
     * @param version the current shape version; must be positive.
     * @param encoder writes a value's fields into a container.
     * @param decoder rebuilds a value from a container, and is responsible for
     *                reading {@link DataContainer#codecVersion()} when it needs to
     *                tell an older shape from the current one.
     * @param <T>     the type converted.
     * @return the codec.
     */
    static <T> DataCodec<T> of(int version,
                               BiConsumer<T, DataContainer> encoder,
                               Function<DataContainer, T> decoder) {
        if (version < 0) {
            throw new IllegalArgumentException(
                    "Version " + version + " is negative");
        }
        if (encoder == null || decoder == null) {
            throw new IllegalArgumentException(
                    "A codec needs both an encoder and a decoder");
        }
        return new DataCodec<>() {
            @Override public void encode(T value, DataContainer target) {
                encoder.accept(value, target);
            }

            @Override public T decode(DataContainer source) {
                return decoder.apply(source);
            }

            @Override public int version() {
                return version;
            }
        };
    }

    // ===============================================================
    // Convenience
    // ===============================================================

    /**
     * @param value the value to convert.
     * @return a new container holding it, stamped with {@link #version()} if non-zero.
     */
    default DataContainer toContainer(T value) {
        DataContainer container = DataContainer.create();
        encode(value, container);
        if (version() != 0) {
            container.stampCodecVersion(version());
        }
        return container;
    }

    /**
     * Converts a whole sequence.
     *
     * @param values the values to convert.
     * @return a list of containers, one per value.
     */
    default DataList toList(List<T> values) {
        DataList list = DataList.of(DataType.COMPOUND);
        for (T value : values) {
            list.add(toContainer(value));
        }
        return list;
    }

    /**
     * Rebuilds a whole sequence.
     *
     * @param list a list of compounds previously written by {@link #toList}.
     * @return the reconstructed values.
     */
    default List<T> fromList(DataList list) {
        if (list.elementType() != DataType.COMPOUND) {
            throw new IllegalArgumentException(
                    "Expected a list of compounds, found a list of "
                    + list.elementType());
        }
        List<T> values = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            values.add(decode(list.getCompound(i)));
        }
        return values;
    }
}
