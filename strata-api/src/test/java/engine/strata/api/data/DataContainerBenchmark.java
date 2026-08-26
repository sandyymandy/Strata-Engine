package engine.strata.api.data;

import org.junit.jupiter.api.Test;

// ===============================================================
// DataContainerBenchmark
// ===============================================================

/**
 * Measures what decoding a container actually costs, so the optimisation applied to
 * it is chosen from evidence rather than from intuition.
 *
 * <p>Not a precise benchmark &mdash; there is no warmup discipline here that would
 * satisfy a microbenchmark harness, and the absolute numbers vary with the machine.
 * It exists to answer one question that does not need that precision: is the dominant
 * cost of a chunk's stored data the parsing, or the fact that it is parsed at all?
 *
 * <p>Asserts nothing about timing. A test that fails when a machine is busy is worse
 * than no test; the numbers are printed and the correctness assertions are elsewhere.
 */
final class DataContainerBenchmark {

    private static final int WARMUP = 2_000;
    private static final int RUNS = 20_000;

    /** A chunk's worth of block-entity data: forty containers of three fields. */
    private static byte[] chunkSectionPayload() {
        DataList furnaces = DataList.of(DataType.COMPOUND);
        for (int i = 0; i < 40; i++) {
            furnaces.add(DataContainer.create()
                    .putInt("burn_time", i)
                    .putInt("cook_time", i * 2)
                    .putString("fuel", "strata:coal"));
        }
        return DataContainer.create().putList("furnaces", furnaces).encode();
    }

    @Test
    void reportDecodeAndPassThroughCost() {
        byte[] payload = chunkSectionPayload();

        for (int i = 0; i < WARMUP; i++) {
            consume(DataContainer.decode(payload).encode());
            consume(DataContainer.lazy(payload).encode());
        }

        long eager = time(() -> consume(DataContainer.decode(payload).encode()));
        long lazy = time(() -> consume(DataContainer.lazy(payload).encode()));
        long lazyRead = time(() -> {
            DataContainer container = DataContainer.lazy(payload);
            consume(container.getList("furnaces").getCompound(0).getInt("burn_time"));
            consume(container.encode());
        });

        System.out.printf(
                "[DataContainerBenchmark] payload=%d bytes, %d runs%n"
                        + "  decode + re-encode (eager) : %6.2f us/op%n"
                        + "  load + save untouched      : %6.2f us/op%n"
                        + "  load + read one + save     : %6.2f us/op%n",
                payload.length, RUNS,
                eager / 1000.0 / RUNS, lazy / 1000.0 / RUNS, lazyRead / 1000.0 / RUNS);
    }

    private static long time(Runnable work) {
        long start = System.nanoTime();
        for (int i = 0; i < RUNS; i++) {
            work.run();
        }
        return System.nanoTime() - start;
    }

    @SuppressWarnings("unused")
    private static void consume(Object value) {
        /* Enough to stop the work being optimised away without measuring the sink. */
        if (value == null) {
            throw new AssertionError("unreachable");
        }
    }
}
