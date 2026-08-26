package engine.strata.client.ui.layout;

// ===============================================================
// Insets
// ===============================================================

/** Space on each side of a box, in logical units. */
public record Insets(float top, float right, float bottom, float left) {

    public static final Insets NONE = new Insets(0, 0, 0, 0);

    public static Insets all(float amount) {
        return new Insets(amount, amount, amount, amount);
    }

    public static Insets of(float vertical, float horizontal) {
        return new Insets(vertical, horizontal, vertical, horizontal);
    }

    public float horizontal() {
        return left + right;
    }

    public float vertical() {
        return top + bottom;
    }
}
