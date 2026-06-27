package dev.strata.core.event;

/**
 * A typed event handle.
 *
 * <p>Plugins obtain an instance from {@link EventFactory} and use
 * {@link #register(T)} to attach a listener.  The Loader invokes
 * {@link #invoker()} to obtain a combined delegate that calls every
 * registered listener.
 *
 * @param <T> the functional interface that defines this event's callback shape.
 */
public interface Event<T> {

    /**
     * Returns the invoker — a single {@code T} instance that, when called,
     * forwards to all registered listeners in registration order.
     */
    T invoker();

    /**
     * Registers a new listener for this event.
     *
     * @param listener the callback to attach; must not be {@code null}.
     * @throws IllegalStateException if called after the registry freeze.
     */
    void register(T listener);
}
