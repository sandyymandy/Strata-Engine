package engine.strata.client.ui.widget;

// ===============================================================
// TextEditor
// ===============================================================

/**
 * A string, a caret and a selection, and every operation that moves them.
 *
 * <p>Knows nothing about pixels, which is the point: a caret that lands one character off
 * after pasting over a selection is a defect in arithmetic, not in drawing, and it should
 * be findable without a window.
 *
 * <p><strong>Selection is an anchor and a caret, not a start and an end.</strong> Which
 * end moves is exactly what shift-arrow has to know, and normalising the pair throws that
 * away &mdash; a selection made leftwards and then extended rightwards would collapse from
 * the wrong side.
 */
public final class TextEditor {

    private final StringBuilder text = new StringBuilder();
    private final int maxLength;

    private int caret;

    /** Where a selection started. Equal to {@link #caret} when nothing is selected. */
    private int anchor;

    public TextEditor(int maxLength) {
        if (maxLength <= 0) {
            throw new IllegalArgumentException(
                    "A field needs room for at least one character");
        }
        this.maxLength = maxLength;
    }

    // ===============================================================
    // State
    // ===============================================================

    public String text() {
        return text.toString();
    }

    public int caret() {
        return caret;
    }

    public int length() {
        return text.length();
    }

    public boolean hasSelection() {
        return caret != anchor;
    }

    public int selectionStart() {
        return Math.min(caret, anchor);
    }

    public int selectionEnd() {
        return Math.max(caret, anchor);
    }

    public String selectedText() {
        return text.substring(selectionStart(), selectionEnd());
    }

    /** Replaces everything and puts the caret at the end, as opening a field with content does. */
    public void set(String value) {
        text.setLength(0);
        text.append(value == null ? "" : value);
        if (text.length() > maxLength) {
            text.setLength(maxLength);
        }
        caret = text.length();
        anchor = caret;
    }

    public void clear() {
        set("");
    }

    // ===============================================================
    // Editing
    // ===============================================================

    /**
     * Inserts text at the caret, replacing the selection if there is one.
     *
     * <p>Truncated to what fits rather than refused whole: pasting a long line into a short
     * field should give what will go in, which is what every other text field does.
     */
    public void insert(String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        deleteSelection();
        int room = maxLength - text.length();
        if (room <= 0) {
            return;
        }
        String usable = value.length() > room ? value.substring(0, room) : value;
        text.insert(caret, usable);
        caret += usable.length();
        anchor = caret;
    }

    /** Backspace: the selection if there is one, otherwise the character before the caret. */
    public void backspace() {
        if (deleteSelection()) {
            return;
        }
        if (caret > 0) {
            text.deleteCharAt(caret - 1);
            caret--;
            anchor = caret;
        }
    }

    /** Delete: the selection if there is one, otherwise the character after the caret. */
    public void delete() {
        if (deleteSelection()) {
            return;
        }
        if (caret < text.length()) {
            text.deleteCharAt(caret);
        }
    }

    /** Removes the word before the caret, which is what ctrl-backspace means. */
    public void backspaceWord() {
        if (deleteSelection()) {
            return;
        }
        int to = previousWord();
        text.delete(to, caret);
        caret = to;
        anchor = caret;
    }

    private boolean deleteSelection() {
        if (!hasSelection()) {
            return false;
        }
        int start = selectionStart();
        text.delete(start, selectionEnd());
        caret = start;
        anchor = start;
        return true;
    }

    // ===============================================================
    // Moving
    // ===============================================================

    /**
     * Moves the caret.
     *
     * @param to        where to put it, clamped into the text.
     * @param selecting whether to keep the anchor, which is what shift does.
     */
    public void moveTo(int to, boolean selecting) {
        caret = Math.max(0, Math.min(text.length(), to));
        if (!selecting) {
            anchor = caret;
        }
    }

    /**
     * Left, and the one case that is not a move: an unshifted left with a selection
     * collapses to its start rather than stepping, which is what every text field does and
     * what makes arrowing out of a selection feel right.
     */
    public void left(boolean selecting, boolean byWord) {
        if (!selecting && hasSelection()) {
            moveTo(selectionStart(), false);
            return;
        }
        moveTo(byWord ? previousWord() : caret - 1, selecting);
    }

    public void right(boolean selecting, boolean byWord) {
        if (!selecting && hasSelection()) {
            moveTo(selectionEnd(), false);
            return;
        }
        moveTo(byWord ? nextWord() : caret + 1, selecting);
    }

    public void home(boolean selecting) {
        moveTo(0, selecting);
    }

    public void end(boolean selecting) {
        moveTo(text.length(), selecting);
    }

    public void selectAll() {
        anchor = 0;
        caret = text.length();
    }

    /** @return the start of the word before the caret, skipping any spaces on the way. */
    private int previousWord() {
        int at = caret;
        while (at > 0 && text.charAt(at - 1) == ' ') {
            at--;
        }
        while (at > 0 && text.charAt(at - 1) != ' ') {
            at--;
        }
        return at;
    }

    private int nextWord() {
        int at = caret;
        int length = text.length();
        while (at < length && text.charAt(at) != ' ') {
            at++;
        }
        while (at < length && text.charAt(at) == ' ') {
            at++;
        }
        return at;
    }
}
