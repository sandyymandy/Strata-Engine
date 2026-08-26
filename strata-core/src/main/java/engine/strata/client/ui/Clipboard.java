package engine.strata.client.ui;

// ===============================================================
// Clipboard
// ===============================================================

/**
 * The system clipboard, as a widget needs it.
 *
 * <p>An interface rather than a direct GLFW call so that the editing model and the widgets
 * can be exercised without a window: copy and paste are two of the operations most worth
 * testing and the least worth needing a display for.
 */
public interface Clipboard {

    String get();

    void set(String text);

    /** A clipboard that remembers nothing, for a UI running without a window. */
    Clipboard NONE = new Clipboard() {

        @Override
        public String get() {
            return "";
        }

        @Override
        public void set(String text) {
        }
    };
}
