//==============================
// EventFactory
//==============================
package dev.strata.core.event;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/*
 * Factory for creating Event instances.
 *
 * Usage mirrors the Fabric API pattern:
 *
 *   public static final Event<MyCallback> MY_EVENT =
 *       EventFactory.createArrayBacked(MyCallback.class, listeners -> (arg) -> {
 *           for (MyCallback cb : listeners) cb.onMyEvent(arg);
 *       });
 *
 * The combiner function receives an array of all registered listeners and must
 * return a single T that delegates to each one. This is evaluated lazily on
 * first call to Event#invoker() and re-evaluated whenever a new listener is
 * registered.
 */
public final class EventFactory {

    private EventFactory() {}

    //==============================
    // Public Factory Method
    //==============================

    /*
     * Creates a new array-backed event.
     *
     * @param <T>      the listener functional interface type.
     * @param type     the Class of T (needed for array creation via reflection).
     * @param combiner a function that takes an array of listeners and returns a combined invoker.
     * @return a new mutable Event.
     */
    @SuppressWarnings("unchecked")
    public static <T> Event<T> createArrayBacked(Class<? super T> type, Function<T[], T> combiner) {
        return new ArrayBackedEvent<>((Class<T>) type, combiner);
    }

    //==============================
    // ArrayBackedEvent Implementation
    //==============================

    private static final class ArrayBackedEvent<T> implements Event<T> {

        private final Class<T>         listenerType;
        private final Function<T[], T> combiner;
        private final List<T>          listeners = new ArrayList<>();

        /* Cached invoker — invalidated whenever a listener is added. */
        private volatile T invoker;

        ArrayBackedEvent(Class<T> listenerType, Function<T[], T> combiner) {
            this.listenerType = listenerType;
            this.combiner     = combiner;
            update();
        }

        @Override
        public synchronized void register(T listener) {
            if (listener == null) throw new NullPointerException("listener must not be null");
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
