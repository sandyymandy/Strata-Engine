//==============================
// Event
//==============================
package dev.strata.core.event;

/*
 * A typed event handle.
 *
 * Plugins obtain an instance from EventFactory and use register(T) to attach
 * a listener. The Loader invokes invoker() to obtain a combined delegate that
 * calls every registered listener.
 *
 * @param <T> the functional interface that defines this event's callback shape.
 */
public interface Event<T> {

    /* Returns the invoker — a single T instance that, when called, forwards
     * to all registered listeners in registration order. */
    T invoker();

    /* Registers a new listener for this event.
     * Throws IllegalStateException if called after the registry freeze. */
    void register(T listener);
}
