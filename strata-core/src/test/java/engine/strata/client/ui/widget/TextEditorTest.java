package engine.strata.client.ui.widget;

import engine.strata.client.ui.widget.TextEditor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// TextEditorTest
// ===============================================================

/**
 * The editing model, without a window.
 *
 * <p>Every case here is arithmetic on a string, a caret and an anchor, and every one of
 * them can be wrong in a way that has nothing to do with drawing &mdash; which is why the
 * model is separate from the widget that draws it.
 */
final class TextEditorTest {

    private static final int MAX = 32;

    private TextEditor editor(String text) {
        TextEditor editor = new TextEditor(MAX);
        editor.set(text);
        return editor;
    }

    // ===============================================================
    // Typing
    // ===============================================================

    @Test
    void settingTextPutsTheCaretAtTheEnd() {
        TextEditor editor = editor("hello");

        assertEquals("hello", editor.text());
        assertEquals(5, editor.caret());
        assertFalse(editor.hasSelection());
    }

    @Test
    void insertingGoesAtTheCaret() {
        TextEditor editor = editor("hll");
        editor.moveTo(1, false);

        editor.insert("e");

        assertEquals("hell", editor.text());
        assertEquals(2, editor.caret());
    }

    /** What every other text field does, and what a short chat box needs. */
    @Test
    void aPasteTooLongForTheFieldIsTruncatedRatherThanRefused() {
        TextEditor editor = editor("");

        editor.insert("x".repeat(MAX * 2));

        assertEquals(MAX, editor.length());
    }

    @Test
    void typingOverASelectionReplacesIt() {
        TextEditor editor = editor("hello world");
        editor.moveTo(0, false);
        editor.moveTo(5, true);

        editor.insert("goodbye");

        assertEquals("goodbye world", editor.text());
        assertEquals(7, editor.caret());
        assertFalse(editor.hasSelection());
    }

    // ===============================================================
    // Deleting
    // ===============================================================

    @Test
    void backspaceTakesTheCharacterBefore() {
        TextEditor editor = editor("hello");

        editor.backspace();

        assertEquals("hell", editor.text());
        assertEquals(4, editor.caret());
    }

    @Test
    void deleteTakesTheCharacterAfterAndLeavesTheCaret() {
        TextEditor editor = editor("hello");
        editor.moveTo(0, false);

        editor.delete();

        assertEquals("ello", editor.text());
        assertEquals(0, editor.caret());
    }

    @Test
    void bothTakeTheWholeSelectionWhenThereIsOne() {
        TextEditor withBackspace = editor("hello world");
        withBackspace.moveTo(5, false);
        withBackspace.moveTo(11, true);
        withBackspace.backspace();
        assertEquals("hello", withBackspace.text());

        TextEditor withDelete = editor("hello world");
        withDelete.moveTo(5, false);
        withDelete.moveTo(11, true);
        withDelete.delete();
        assertEquals("hello", withDelete.text());
    }

    @Test
    void backspaceAtTheStartDoesNothing() {
        TextEditor editor = editor("hi");
        editor.home(false);

        editor.backspace();

        assertEquals("hi", editor.text());
        assertEquals(0, editor.caret());
    }

    @Test
    void backspaceByWordTakesTheWordAndTheSpaceBeforeIt() {
        TextEditor editor = editor("hello there world");

        editor.backspaceWord();

        assertEquals("hello there ", editor.text());
    }

    // ===============================================================
    // Moving and selecting
    // ===============================================================

    @Test
    void shiftExtendsAndPlainMovementCollapses() {
        TextEditor editor = editor("hello");
        editor.home(false);

        editor.right(true, false);
        editor.right(true, false);
        assertTrue(editor.hasSelection());
        assertEquals("he", editor.selectedText());

        editor.right(false, false);
        assertFalse(editor.hasSelection());
    }

    /**
     * The case a naive implementation gets wrong: an unshifted arrow out of a selection
     * collapses to the far side rather than stepping one from the caret.
     */
    @Test
    void anArrowOutOfASelectionCollapsesToItsEdge() {
        TextEditor editor = editor("hello");
        editor.moveTo(1, false);
        editor.moveTo(4, true);

        editor.left(false, false);
        assertEquals(1, editor.caret(), "left should collapse to the start of the selection");

        editor.moveTo(1, false);
        editor.moveTo(4, true);
        editor.right(false, false);
        assertEquals(4, editor.caret(), "right should collapse to the end");
    }

    /**
     * Which end moves is what an anchor is for. Selecting leftwards then extending
     * rightwards has to shrink the selection from the left, not from the right.
     */
    @Test
    void aSelectionMadeLeftwardsShrinksFromTheEndThatMoved() {
        TextEditor editor = editor("hello");
        editor.end(false);
        editor.left(true, false);
        editor.left(true, false);
        assertEquals("lo", editor.selectedText());

        editor.right(true, false);
        assertEquals("o", editor.selectedText());
    }

    @Test
    void movementStopsAtTheEnds() {
        TextEditor editor = editor("hi");
        editor.home(false);
        editor.left(false, false);
        assertEquals(0, editor.caret());

        editor.end(false);
        editor.right(false, false);
        assertEquals(2, editor.caret());
    }

    @Test
    void wordMovementJumpsOverWordsAndTheirSpaces() {
        TextEditor editor = editor("hello there world");
        editor.home(false);

        editor.right(false, true);
        assertEquals(6, editor.caret());

        editor.left(false, true);
        assertEquals(0, editor.caret());
    }

    @Test
    void selectAllCoversEverything() {
        TextEditor editor = editor("hello");
        editor.moveTo(2, false);

        editor.selectAll();

        assertEquals("hello", editor.selectedText());
        assertEquals(5, editor.caret());
    }

    @Test
    void aCaretPutOutsideTheTextIsClamped() {
        TextEditor editor = editor("hi");

        editor.moveTo(99, false);
        assertEquals(2, editor.caret());

        editor.moveTo(-5, false);
        assertEquals(0, editor.caret());
    }
}
