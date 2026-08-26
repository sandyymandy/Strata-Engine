package engine.strata.client.input;

// ===============================================================
// InputState
// ===============================================================

/**
 * The four discrete phases an input can be in during a frame or tick.
 *
 * <p>{@link #JUST_PRESSED} and {@link #JUST_RELEASED} are edge states that hold
 * for exactly one sampling step; {@link #HELD} and {@link #IDLE} are the steady
 * states between edges. Separating edges from steady state lets game code
 * distinguish "began pressing this step" from "still pressing".
 */
public enum InputState {
    IDLE,
    JUST_PRESSED,
    HELD,
    JUST_RELEASED
}
