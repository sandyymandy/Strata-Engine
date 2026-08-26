package engine.strata.api.data;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// DataContainerTest
// ===============================================================

/**
 * Covers the structured data format: the round trip, the atom table that makes it
 * worth having, custom types through codecs, and the two properties that cannot be
 * retrofitted later &mdash; deterministic encoding and unknown-key preservation.
 */
final class DataContainerTest {

    // ===============================================================
    // Fixtures
    // ===============================================================

    private record Vec3(double x, double y, double z) {

        static final DataCodec<Vec3> CODEC = DataCodec.of(
                (vec, out) -> out.putDouble("x", vec.x())
                                 .putDouble("y", vec.y())
                                 .putDouble("z", vec.z()),
                in -> new Vec3(in.getDouble("x"), in.getDouble("y"), in.getDouble("z")));
    }

    private record Building(String name, Vec3 origin, List<Vec3> corners) {

        static final DataCodec<Building> CODEC = DataCodec.of(
                (building, out) -> out.putString("name", building.name())
                                      .put("origin", Vec3.CODEC, building.origin())
                                      .putList("corners", Vec3.CODEC, building.corners()),
                in -> new Building(in.getString("name"),
                        in.get("origin", Vec3.CODEC),
                        in.getList("corners", Vec3.CODEC)));
    }

    // ===============================================================
    // Round Trip
    // ===============================================================

    @Test
    void everyScalarTypeSurvivesTheRoundTrip() {
        DataContainer original = DataContainer.create()
                .putByte("b", (byte) -7)
                .putShort("s", (short) -30000)
                .putInt("i", 1234567)
                .putLong("l", -9876543210L)
                .putFloat("f", 0.5f)
                .putDouble("d", -2.25)
                .putBoolean("yes", true)
                .putBoolean("no", false)
                .putString("text", "strata:coal")
                .putBytes("blob", new byte[]{1, 2, 3, 4});

        DataContainer decoded = DataContainer.decode(original.encode());

        assertEquals((byte) -7, decoded.getByte("b"));
        assertEquals((short) -30000, decoded.getShort("s"));
        assertEquals(1234567, decoded.getInt("i"));
        assertEquals(-9876543210L, decoded.getLong("l"));
        assertEquals(0.5f, decoded.getFloat("f"));
        assertEquals(-2.25, decoded.getDouble("d"));
        assertTrue(decoded.getBoolean("yes"));
        assertFalse(decoded.getBoolean("no"));
        assertEquals("strata:coal", decoded.getString("text"));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, decoded.getBytes("blob"));
        assertEquals(original, decoded);
    }

    @Test
    void nestedCompoundsAndListsSurviveTheRoundTrip() {
        DataContainer inner = DataContainer.create().putInt("depth", 2);
        DataContainer original = DataContainer.create()
                .putCompound("nested", inner)
                .putList("numbers", DataList.ofInts(1, 2, 3, 400000))
                .putList("names", DataList.ofStrings("alpha", "beta"))
                .putList("flags", DataList.of(DataType.BOOL).add(true).add(false));

        DataContainer decoded = DataContainer.decode(original.encode());

        assertEquals(2, decoded.getCompound("nested").getInt("depth"));
        assertEquals(400000, decoded.getList("numbers").getInt(3));
        assertEquals("beta", decoded.getList("names").getString(1));
        assertEquals(true, decoded.getList("flags").get(0));
        assertEquals(false, decoded.getList("flags").get(1));
    }

    @Test
    void anEmptyContainerRoundTrips() {
        DataContainer decoded = DataContainer.decode(DataContainer.create().encode());
        assertTrue(decoded.isEmpty());
    }

    @Test
    void encodingIsDeterministic() {
        /*
         * The same container must always produce identical bytes. Without this a
         * chunk would look changed on every save and no two builds could compare
         * payloads, so it is a hard requirement rather than an incidental property
         * of the map implementation.
         */
        DataContainer container = DataContainer.create()
                .putInt("a", 1)
                .putString("b", "two")
                .putCompound("c", DataContainer.create().putBoolean("d", true));

        assertArrayEquals(container.encode(), container.encode());
        assertArrayEquals(container.encode(), DataContainer.decode(container.encode()).encode());
    }

    // ===============================================================
    // Atom Table
    // ===============================================================

    @Test
    void repeatedKeysAndStringsAreStoredOnce() {
        /*
         * The central efficiency claim. Forty block entities holding the same field
         * names and the same fuel identifier must pay for those strings once, not
         * forty times.
         */
        DataList furnaces = DataList.of(DataType.COMPOUND);
        for (int i = 0; i < 40; i++) {
            furnaces.add(DataContainer.create()
                    .putInt("burn_time", i)
                    .putString("fuel", "strata:coal"));
        }
        DataContainer chunk = DataContainer.create().putList("furnaces", furnaces);

        assertEquals(4, chunk.atomsForTesting().size(),
                "expected exactly: furnaces, burn_time, fuel, strata:coal");

        /*
         * And the size follows from it. Forty furnaces at roughly six bytes each,
         * plus one copy of the strings, must stay far below what one name-per-field
         * encoding would cost — forty repetitions of "burn_time" alone is 360 bytes.
         */
        assertTrue(chunk.encode().length < 350,
                "forty furnaces encoded to " + chunk.encode().length + " bytes");
    }

    @Test
    void aBooleanCostsNoPayload() {
        /*
         * Same key, same entry header, same atom table — the byte is the only
         * difference, so what is left is exactly the payload the boolean does not pay.
         */
        int withByte = DataContainer.create().putByte("f", (byte) 1).encode().length;
        int withBool = DataContainer.create().putBoolean("f", true).encode().length;

        assertEquals(1, withByte - withBool,
                "a boolean rides in the entry header's flag bit and has no payload");
    }

    @Test
    void smallNumbersCostOneByte() {
        DataContainer small = DataContainer.create().putInt("n", 40);
        DataContainer large = DataContainer.create().putInt("n", 1 << 30);

        assertEquals(4, large.encode().length - small.encode().length,
                "a small integer must not pay for the range it does not use");
    }

    // ===============================================================
    // Custom Types
    // ===============================================================

    @Test
    void aCustomTypeRoundTripsThroughItsCodec() {
        Vec3 origin = new Vec3(1.5, -2.0, 64.25);

        DataContainer container = DataContainer.create().put("origin", Vec3.CODEC, origin);
        Vec3 restored = DataContainer.decode(container.encode()).get("origin", Vec3.CODEC);

        assertEquals(origin, restored);
    }

    @Test
    void codecsComposeToAnyDepth() {
        /*
         * A building holds vectors, and its codec reaches them through the vector's
         * own codec. Nothing in the format knows what either type is.
         */
        Building original = new Building("workshop",
                new Vec3(0, 64, 0),
                List.of(new Vec3(1, 64, 1), new Vec3(-1, 64, -1), new Vec3(1, 70, -1)));

        DataContainer container = DataContainer.create().put("building", Building.CODEC, original);
        Building restored = DataContainer.decode(container.encode()).get("building", Building.CODEC);

        assertEquals(original, restored);
        assertEquals(3, restored.corners().size());
        assertEquals(new Vec3(1, 70, -1), restored.corners().get(2));
    }

    @Test
    void aListOfCustomTypesRoundTrips() {
        List<Vec3> path = List.of(new Vec3(0, 0, 0), new Vec3(1, 1, 1), new Vec3(2, 4, 8));

        DataContainer container = DataContainer.create().putList("path", Vec3.CODEC, path);
        List<Vec3> restored = DataContainer.decode(container.encode()).getList("path", Vec3.CODEC);

        assertEquals(path, restored);
    }

    @Test
    void anAbsentCustomTypeFallsBackRatherThanThrowing() {
        DataContainer empty = DataContainer.create();

        assertEquals(new Vec3(0, 0, 0), empty.get("origin", Vec3.CODEC, new Vec3(0, 0, 0)));
        assertTrue(empty.getList("path", Vec3.CODEC).isEmpty());
    }

    @Test
    void aVersionedCodecStampsItsShapeVersion() {
        DataCodec<Integer> versioned = DataCodec.of(3,
                (value, out) -> out.putInt("v", value),
                in -> in.getInt("v"));

        DataContainer stored = versioned.toContainer(7);

        assertEquals(3, stored.codecVersion());
        assertEquals(7, versioned.decode(stored));
        assertEquals(0, DataContainer.create().codecVersion(),
                "an unversioned codec must spend no bytes on a version");
    }

    // ===============================================================
    // Deferred Decoding
    // ===============================================================

    @Test
    void untouchedDataIsWrittenBackByteForByte() {
        /*
         * The pass-through case: loaded, never inspected, written back out. It must
         * produce identical bytes, because that is what makes returning the source
         * array a valid substitute for re-encoding.
         */
        byte[] original = DataContainer.create()
                .putInt("burn_time", 40)
                .putString("fuel", "strata:coal")
                .putCompound("nested", DataContainer.create().putBoolean("lit", true))
                .encode();

        assertArrayEquals(original, DataContainer.lazy(original).encode());
    }

    @Test
    void readingDoesNotDiscardTheSourceBytes() {
        /* A read cannot change what should be written, so the shortcut survives it. */
        byte[] original = DataContainer.create().putInt("x", 7).encode();

        DataContainer container = DataContainer.lazy(original);
        assertEquals(7, container.getInt("x"));

        assertArrayEquals(original, container.encode());
    }

    @Test
    void writingAfterDeferredDecodingKeepsEverythingItHadRead() {
        /*
         * The ordering hazard: a mutation drops the source bytes, so it has to parse
         * them first or the entries it was about to change would vanish with them.
         */
        byte[] original = DataContainer.create()
                .putInt("kept", 1)
                .putString("myaddon:other", "still here")
                .encode();

        DataContainer container = DataContainer.lazy(original);
        container.putInt("added", 2);

        DataContainer reloaded = DataContainer.decode(container.encode());
        assertEquals(1, reloaded.getInt("kept"));
        assertEquals("still here", reloaded.getString("myaddon:other"));
        assertEquals(2, reloaded.getInt("added"));
    }

    @Test
    void removingAfterDeferredDecodingWorksToo() {
        byte[] original = DataContainer.create().putInt("a", 1).putInt("b", 2).encode();

        DataContainer container = DataContainer.lazy(original);
        assertTrue(container.remove("a"));

        DataContainer reloaded = DataContainer.decode(container.encode());
        assertFalse(reloaded.contains("a"));
        assertEquals(2, reloaded.getInt("b"));
    }

    @Test
    void renamingAfterDeferredDecodingWorksToo() {
        byte[] original = DataContainer.create().putInt("speed", 9).encode();

        DataContainer container = DataContainer.lazy(original);
        container.renameKey("speed", "throughput");

        DataContainer reloaded = DataContainer.decode(container.encode());
        assertEquals(9, reloaded.getInt("throughput"));
        assertFalse(reloaded.contains("speed"));
    }

    @Test
    void copyingUnparsedDataDoesNotForceAParse() {
        byte[] original = DataContainer.create().putInt("x", 1).encode();

        DataContainer copy = DataContainer.lazy(original).copy();

        assertArrayEquals(original, copy.encode());
        assertEquals(1, copy.getInt("x"));
    }

    @Test
    void aCopyDoesNotShareStateWithTheContainerItCameFrom() {
        DataContainer source = DataContainer.lazy(
                DataContainer.create().putInt("x", 1).encode());

        DataContainer copy = source.copy();
        copy.putInt("x", 99);

        assertEquals(1, source.getInt("x"));
    }

    @Test
    void deferredDataStillRefusesMalformedBytes() {
        DataContainer container = DataContainer.lazy(new byte[]{1, 2, 3, 4, 5, 6, 7, 8});

        assertThrows(IllegalArgumentException.class, () -> container.getInt("anything"));
    }

    @Test
    void theCallerGetsItsOwnArrayBack() {
        /* Handing out the internal array would let a caller corrupt the container. */
        byte[] original = DataContainer.create().putInt("x", 1).encode();
        DataContainer container = DataContainer.lazy(original);

        byte[] first = container.encode();
        first[5] = (byte) 0xFF;

        assertArrayEquals(original, container.encode());
    }

    // ===============================================================
    // Unknown Keys
    // ===============================================================

    @Test
    void unknownKeysSurviveAReadModifyWriteCycle() {
        /*
         * The commitment that cannot be added later: playing once without an addon
         * installed must not delete the data that addon was keeping. By the time a
         * dropped key is noticed it is already gone.
         */
        DataContainer written = DataContainer.create()
                .putInt("known", 1)
                .putString("myaddon:unknown", "keep me")
                .putCompound("myaddon:nested",
                        DataContainer.create().putLong("deep", 42L));

        DataContainer reloaded = DataContainer.decode(written.encode());
        reloaded.putInt("known", 2);
        DataContainer rewritten = DataContainer.decode(reloaded.encode());

        assertEquals(2, rewritten.getInt("known"));
        assertEquals("keep me", rewritten.getString("myaddon:unknown"));
        assertEquals(42L, rewritten.getCompound("myaddon:nested").getLong("deep"));
    }

    // ===============================================================
    // Access Rules
    // ===============================================================

    @Test
    void integralTypesWidenButDecimalsDoNotNarrow() {
        DataContainer container = DataContainer.create()
                .putByte("small", (byte) 7)
                .putDouble("real", 1.5);

        assertEquals(7L, container.getLong("small"), "a byte must widen into a long");
        assertEquals(7.0, container.getDouble("small"));
        assertThrows(IllegalStateException.class, () -> container.getInt("real"),
                "reading a double as a whole number would silently truncate");
    }

    @Test
    void readingAnAbsentFieldNamesTheFieldsThatArePresent() {
        DataContainer container = DataContainer.create().putInt("present", 1);

        IllegalStateException failure =
                assertThrows(IllegalStateException.class, () -> container.getInt("absent"));
        assertTrue(failure.getMessage().contains("present"),
                "the failure should show what the container does hold");
    }

    @Test
    void readingAFieldAsTheWrongTypeIsRefused() {
        DataContainer container = DataContainer.create().putString("text", "hello");

        assertThrows(IllegalStateException.class, () -> container.getInt("text"));
        assertThrows(IllegalStateException.class, () -> container.getCompound("text"));
    }

    @Test
    void anOptionalFieldReadsThroughItsFallback() {
        DataContainer container = DataContainer.create();

        assertEquals(5, container.getInt("missing", 5));
        assertEquals("none", container.getString("missing", "none"));
        assertTrue(container.getBoolean("missing", true));
    }

    @Test
    void nullValuesAreRefusedRatherThanStored() {
        DataContainer container = DataContainer.create();

        assertThrows(IllegalArgumentException.class, () -> container.putString("k", null));
        assertThrows(IllegalArgumentException.class, () -> container.putCompound("k", null));
    }

    @Test
    void aListRefusesAValueOfTheWrongType() {
        DataList ints = DataList.ofInts(1, 2, 3);
        assertThrows(IllegalArgumentException.class, () -> ints.add("not an int"));
    }

    // ===============================================================
    // Editing
    // ===============================================================

    @Test
    void renamingAKeyKeepsItsValue() {
        DataContainer container = DataContainer.create().putInt("speed", 10);

        container.renameKey("speed", "throughput");

        assertFalse(container.contains("speed"));
        assertEquals(10, container.getInt("throughput"));
    }

    @Test
    void copyingSharesNoMutableStructure() {
        DataContainer original = DataContainer.create()
                .putCompound("nested", DataContainer.create().putInt("x", 1))
                .putBytes("blob", new byte[]{1, 2});

        DataContainer copy = original.copy();
        copy.getCompound("nested").putInt("x", 99);
        copy.getBytes("blob")[0] = 9;

        assertEquals(1, original.getCompound("nested").getInt("x"));
        assertArrayEquals(new byte[]{1, 2}, original.getBytes("blob"));
    }

    // ===============================================================
    // Malformed Input
    // ===============================================================

    @Test
    void dataThatIsNotAContainerIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> DataContainer.decode(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
        assertThrows(IllegalArgumentException.class, () -> DataContainer.decode(new byte[0]));
    }

    @Test
    void truncatedDataIsRefusedRatherThanMisread() {
        byte[] encoded = DataContainer.create()
                .putString("text", "a reasonably long value")
                .putList("numbers", DataList.ofInts(1, 2, 3, 4, 5))
                .encode();

        byte[] truncated = new byte[encoded.length / 2];
        System.arraycopy(encoded, 0, truncated, 0, truncated.length);

        assertThrows(IllegalArgumentException.class, () -> DataContainer.decode(truncated));
    }

    @Test
    void anUnknownTypeIdIsNamedRatherThanGuessedAt() {
        assertThrows(IllegalArgumentException.class, () -> DataType.byId(31));
    }
}
