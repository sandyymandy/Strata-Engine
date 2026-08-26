package engine.strata.api.event;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// EventRegistrationCloseTest
// ===============================================================

/**
 * Covers the one-way registration boundary that the loader closes after the
 * initialization entrypoints.
 *
 * <p>Isolated in its own class because {@link EventFactory#closeRegistration()}
 * sets process-wide state with no reopen &mdash; deliberately, since reopening it
 * at runtime would let listener order drift. The build forks a JVM per test class
 * in this module so closing it here cannot affect any other test.
 */
final class EventRegistrationCloseTest {

    private interface Notify {
        void onNotify(String message);
    }

    private static Event<Notify> notifyEvent(List<String> log) {
        return EventFactory.createArrayBacked(Notify.class, listeners -> message -> {
            for (Notify listener : listeners) listener.onNotify(message);
        });
    }

    @Test
    void closingRegistrationBlocksNewListenersButKeepsExistingOnesLive() {
        List<String> log = new ArrayList<>();
        Event<Notify> event = notifyEvent(log);

        assertFalse(EventFactory.isRegistrationClosed(),
                "registration must start open so init entrypoints can subscribe");
        event.register(message -> log.add("early:" + message));

        EventFactory.closeRegistration();
        assertTrue(EventFactory.isRegistrationClosed());

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> event.register(message -> log.add("late:" + message)),
                "subscribing after the boundary must fail fast, not silently reorder dispatch");
        assertTrue(thrown.getMessage().contains("Notify"),
                "the failure must name the event so the offending listener is findable: "
                        + thrown.getMessage());

        /* Dispatch must be unaffected — closing gates registration, not invocation. */
        event.invoker().onNotify("go");
        assertEquals(List.of("early:go"), log);

        /* Idempotent: the loader must be able to call it without guarding. */
        EventFactory.closeRegistration();
        assertTrue(EventFactory.isRegistrationClosed());
    }
}
