package engine.strata.api.event;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// EventTest
// ===============================================================

/**
 * Covers {@link Event} dispatch, listener ordering, and the cancellable
 * {@link EventResult} short-circuit.
 *
 * <p>The registration-closed boundary is deliberately <em>not</em> exercised
 * here: {@link EventFactory#closeRegistration()} sets process-wide state with no
 * reopen, so a test that closed it would leak into every test running after it in
 * the same JVM. {@link EventRegistrationCloseTest} covers it in isolation.
 */
final class EventTest {

    /** Simple void callback. */
    private interface Notify {
        void onNotify(String message);
    }

    /** Cancellable callback returning a verdict. */
    private interface Attempt {
        EventResult onAttempt(String action);
    }

    private static Event<Notify> notifyEvent(List<String> log) {
        return EventFactory.createArrayBacked(Notify.class, listeners -> message -> {
            for (Notify listener : listeners) listener.onNotify(message);
        });
    }

    private static Event<Attempt> attemptEvent() {
        return EventFactory.createArrayBacked(Attempt.class, listeners -> action -> {
            for (Attempt listener : listeners) {
                EventResult result = listener.onAttempt(action);
                if (result.isDecisive()) return result;
            }
            return EventResult.PASS;
        });
    }

    // ===============================================================
    // Dispatch
    // ===============================================================

    @Test
    void invokerWithNoListenersIsSafeToCall() {
        List<String> log = new ArrayList<>();
        Event<Notify> event = notifyEvent(log);

        event.invoker().onNotify("ignored");

        assertTrue(log.isEmpty(), "an event with no listeners must be a no-op, not a crash");
    }

    @Test
    void listenersRunInRegistrationOrder() {
        List<String> log = new ArrayList<>();
        Event<Notify> event = notifyEvent(log);

        event.register(message -> log.add("first:" + message));
        event.register(message -> log.add("second:" + message));
        event.register(message -> log.add("third:" + message));

        event.invoker().onNotify("go");

        assertEquals(List.of("first:go", "second:go", "third:go"), log,
                "invocation order must follow registration order for reproducible simulation");
    }

    @Test
    void invokerReflectsListenersAddedAfterAnEarlierInvocation() {
        List<String> log = new ArrayList<>();
        Event<Notify> event = notifyEvent(log);
        event.register(message -> log.add("a"));

        event.invoker().onNotify("x");
        event.register(message -> log.add("b"));
        event.invoker().onNotify("y");

        assertEquals(List.of("a", "a", "b"), log,
                "the cached invoker must be invalidated when a listener is added");
    }

    @Test
    void nullListenerIsRejected() {
        Event<Notify> event = notifyEvent(new ArrayList<>());
        assertThrows(NullPointerException.class, () -> event.register(null));
    }

    // ===============================================================
    // Cancellable dispatch
    // ===============================================================

    @Test
    void allPassMeansPass() {
        Event<Attempt> event = attemptEvent();
        event.register(action -> EventResult.PASS);
        event.register(action -> EventResult.PASS);

        assertEquals(EventResult.PASS, event.invoker().onAttempt("break"));
    }

    @Test
    void firstDecisiveVerdictWinsAndLaterListenersDoNotRun() {
        Event<Attempt> event = attemptEvent();
        List<String> ran = new ArrayList<>();

        event.register(action -> { ran.add("first"); return EventResult.PASS; });
        event.register(action -> { ran.add("second"); return EventResult.DENY; });
        event.register(action -> { ran.add("third"); return EventResult.ALLOW; });

        assertEquals(EventResult.DENY, event.invoker().onAttempt("break"));
        assertEquals(List.of("first", "second"), ran,
                "a decisive verdict must short-circuit the remaining listeners");
    }

    @Test
    void allowShortCircuitsAheadOfALaterDeny() {
        Event<Attempt> event = attemptEvent();
        event.register(action -> EventResult.ALLOW);
        event.register(action -> EventResult.DENY);

        assertEquals(EventResult.ALLOW, event.invoker().onAttempt("break"),
                "ALLOW must override a later DENY, which is what distinguishes it from PASS");
    }

    // ===============================================================
    // EventResult semantics
    // ===============================================================

    @Test
    void resultPredicatesMatchTheirNames() {
        assertFalse(EventResult.PASS.isDecisive());
        assertTrue(EventResult.ALLOW.isDecisive());
        assertTrue(EventResult.DENY.isDecisive());

        assertFalse(EventResult.PASS.isDenied());
        assertFalse(EventResult.ALLOW.isDenied());
        assertTrue(EventResult.DENY.isDenied());
    }
}
