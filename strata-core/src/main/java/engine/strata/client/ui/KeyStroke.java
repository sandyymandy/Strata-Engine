package engine.strata.client.ui;

// ===============================================================
// KeyStroke
// ===============================================================

/**
 * One press of one key, with what was held down with it.
 *
 * <p>Queued rather than polled, and repeats are in the queue. Holding backspace has to
 * delete repeatedly at the rate the operating system decided; a widget reading a held flag
 * once a frame would delete at frame rate instead, which is a different speed on every
 * machine.
 *
 * @param key    the GLFW key code.
 * @param ctrl   whether control (or command) was held.
 * @param shift  whether shift was held.
 */
public record KeyStroke(int key, boolean ctrl, boolean shift) {
}
