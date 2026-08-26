package engine.strata.api.event;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Factory for creating {@link Event} instances.
 *
 * <p>Usage example:
 * <pre>{@code
 * public static final Event<MyCallback> MY_EVENT =
 *     EventFactory.createArrayBacked(MyCallback.class, listeners -> arg -> {
 *         for (MyCallback cb : listeners) cb.onMyEvent(arg);
 *     });
 * }</pre>
 *
 * <p>The {@code combiner} function receives an array of all registered
 * listeners and must return a single {@code T} that delegates to each one.
 * The invoker is re-evaluated whenever a new listener is registered.
 *
 * <h2>Cancellable events</h2>
 * An event representing an action the engine is about to take uses a callback
 * returning {@link EventResult}, and its combiner stops at the first listener
 * that returns a decisive verdict:
 *
 * <pre>{@code
 * public static final Event<BlockBreak> BLOCK_BREAK =
 *     EventFactory.createArrayBacked(BlockBreak.class, listeners -> (world, pos, state, player) -> {
 *         for (BlockBreak listener : listeners) {
 *             EventResult result = listener.onBlockBreak(world, pos, state, player);
 *             if (result.isDecisive()) return result;
 *         }
 *         return EventResult.PASS;
 *     });
 * }</pre>
 *
 * The short-circuit lives in the combiner rather than in a dedicated factory
 * method, because the callback's parameter list differs per event and no generic
 * implementation can invoke it.
 */
public final class EventFactory {

    private EventFactory() {}

    // ===============================================================
    // Public Factory Method
    // ===============================================================

    /**
     * Creates a new array-backed event.
     *
     * @param <T>      the listener functional interface type.
     * @param type     the {@link Class} of {@code T}, required for reflective array creation.
     * @param combiner a function that takes an array of listeners and returns a combined invoker.
     * @return a new mutable {@link Event}.
     */
    @SuppressWarnings("unchecked")
    public static <T> Event<T> createArrayBacked(Class<? super T> type, Function<T[], T> combiner) {
        return new ArrayBackedEvent<>((Class<T>) type, combiner);
    }

    // ===============================================================
    // Registration Lifecycle
    // ===============================================================

    /**
     * Set once the loader closes listener registration.
     * <p>
     * Registration is open during the {@code PreLaunch} and {@code Initialization}
     * entrypoint stages and closed immediately after, alongside the registry
     * freeze. Fixing the listener set at a known point makes invocation order a
     * function of plugin load order alone, which the DAG already makes
     * deterministic &mdash; a prerequisite for reproducible simulation.
     */
    private static volatile boolean registrationClosed = false;

    /**
     * Closes listener registration for every event. Called once by the loader
     * bootstrap, immediately after the initialization entrypoints have run.
     */
    public static void closeRegistration() {
        registrationClosed = true;
    }

    /** @return {@code true} once listener registration has been closed. */
    public static boolean isRegistrationClosed() {
        return registrationClosed;
    }

    // ===============================================================
    // ArrayBackedEvent
    // ===============================================================

    private static final class ArrayBackedEvent<T> implements Event<T> {

        private final Class<T>         listenerType;
        private final Function<T[], T> combiner;
        private final List<T>          listeners = new ArrayList<>();

        /** Cached invoker — invalidated whenever a listener is added. */
        private volatile T invoker;

        ArrayBackedEvent(Class<T> listenerType, Function<T[], T> combiner) {
            this.listenerType = listenerType;
            this.combiner     = combiner;
            update();
        }

        @Override
        public synchronized void register(T listener) {
            if (listener == null) throw new NullPointerException("listener must not be null");
            if (registrationClosed) {
                throw new IllegalStateException(
                        "Listener registration is closed for "
                        + listenerType.getSimpleName()
                        + ". Subscribe during a PreLaunch or Initialization entrypoint.");
            }
            listeners.add(listener);
            update();
        }

        @Override
        public T invoker() {
            return invoker;
        }

        @SuppressWarnings("unchecked")
        private void update() {
            T[] array = (T[]) Array.newInstance(listenerType, listeners.size());
            invoker = combiner.apply(listeners.toArray(array));
        }
    }
}
