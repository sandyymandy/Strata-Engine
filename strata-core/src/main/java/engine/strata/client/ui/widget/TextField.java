package engine.strata.client.ui.widget;

import engine.strata.client.ui.KeyStroke;
import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.layout.Rect;
import org.lwjgl.glfw.GLFW;

import java.util.function.Consumer;

// ===============================================================
// TextField
// ===============================================================

/**
 * An editable line: a {@link TextEditor} that draws itself and can be clicked into.
 *
 * <p>Reusable on any screen. It owns no keybinds and no connection &mdash; it is given a
 * {@link UiInput} and a rectangle, and whoever placed it decides what a finished line
 * means.
 *
 * <p>Enter and Escape are deliberately <em>not</em> consumed here: they end the field
 * rather than editing it, and which of the two happens is the caller's decision. It
 * reports them and does nothing.
 */
public final class TextField extends Widget {

    private static final float PADDING = 4.0f;

    /** Narrower than this and there is no room to see what is being typed. */
    private static final float MIN_WIDTH = 48.0f;
    private static final float CARET_BLINK_MS = 530.0f;

    private final TextEditor editor;
    private final float scale;

    /** First visible character, so a line longer than the box scrolls rather than clips. */
    private int scrollFrom;

    private boolean dragging;
    private long lastEditAt = System.currentTimeMillis();

    private Consumer<String> onSubmit;
    private Runnable onCancel;

    public TextField(int maxLength, float scale) {
        this.editor = new TextEditor(maxLength);
        this.scale = scale;
    }

    /** What a finished line means, which belongs to whoever placed the field. */
    public TextField onSubmit(Consumer<String> onSubmit) {
        this.onSubmit = onSubmit;
        return this;
    }

    public TextField onCancel(Runnable onCancel) {
        this.onCancel = onCancel;
        return this;
    }

    @Override
    public boolean focusable() {
        return true;
    }

    @Override
    public void onFocusChanged(boolean focused) {
        setFocused(focused);
    }

    @Override
    public float preferredWidth(UiBuilder ui) {
        return Math.max(MIN_WIDTH, ui.textWidth(editor.text(), scale) + PADDING * 2.0f);
    }

    @Override
    public float preferredHeight(UiBuilder ui) {
        return ui.lineHeight(scale) + PADDING * 2.0f;
    }

    @Override
    public float minimumWidth(UiBuilder ui) {
        return MIN_WIDTH;
    }

    // ===============================================================
    // State
    // ===============================================================

    public TextEditor editor() {
        return editor;
    }

    public String text() {
        return editor.text();
    }

    public void setText(String text) {
        editor.set(text);
        lastEditAt = System.currentTimeMillis();
    }

    public void clear() {
        editor.clear();
        scrollFrom = 0;
    }

    private boolean focused;

    public boolean isFocused() {
        return focused;
    }

    public void setFocused(boolean focused) {
        this.focused = focused;
        if (!focused) {
            dragging = false;
        }
    }

    // ===============================================================
    // Input
    // ===============================================================

    /**
     * Applies one frame of input.
     *
     * @param in  what happened this frame.
     * @param ui  the builder, for measuring text when a click has to become a caret index.
     * @param x   the box's left edge.
     * @param y   the box's top edge.
     * @param w   the box's width.
     * @param h   the box's height.
     * @return the keys that end the field rather than edit it, for the caller to act on.
     */
    @Override
    public boolean handle(UiInput in, UiBuilder ui) {
        Rect box = bounds();
        float x = box.x();
        float y = box.y();
        float w = box.width();
        float h = box.height();
        boolean submitted = false;
        boolean cancelled = false;
        boolean took = false;

        if (in.mousePressed()) {
            boolean inside = in.mouseX() >= x && in.mouseX() <= x + w
                    && in.mouseY() >= y && in.mouseY() <= y + h;
            if (inside) {
                focused = true;
                dragging = true;
                took = true;
                editor.moveTo(indexAt(ui, in.mouseX(), x), in.keys().isEmpty() && shiftHeld(in));
            }
        }
        if (!in.mouseDown()) {
            dragging = false;
        } else if (dragging && focused) {
            /* Dragging extends rather than moves, which is what makes a drag a selection. */
            editor.moveTo(indexAt(ui, in.mouseX(), x), true);
        }

        if (!focused) {
            return took;
        }

        for (KeyStroke stroke : in.keys()) {
            switch (stroke.key()) {
                case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> submitted = true;
                case GLFW.GLFW_KEY_ESCAPE -> cancelled = true;
                case GLFW.GLFW_KEY_BACKSPACE -> {
                    if (stroke.ctrl()) {
                        editor.backspaceWord();
                    } else {
                        editor.backspace();
                    }
                    edited();
                }
                case GLFW.GLFW_KEY_DELETE -> {
                    editor.delete();
                    edited();
                }
                case GLFW.GLFW_KEY_LEFT -> {
                    editor.left(stroke.shift(), stroke.ctrl());
                    edited();
                }
                case GLFW.GLFW_KEY_RIGHT -> {
                    editor.right(stroke.shift(), stroke.ctrl());
                    edited();
                }
                case GLFW.GLFW_KEY_HOME -> {
                    editor.home(stroke.shift());
                    edited();
                }
                case GLFW.GLFW_KEY_END -> {
                    editor.end(stroke.shift());
                    edited();
                }
                case GLFW.GLFW_KEY_A -> {
                    if (stroke.ctrl()) {
                        editor.selectAll();
                        edited();
                    }
                }
                case GLFW.GLFW_KEY_C -> {
                    if (stroke.ctrl() && editor.hasSelection()) {
                        in.clipboard().set(editor.selectedText());
                    }
                }
                case GLFW.GLFW_KEY_X -> {
                    if (stroke.ctrl() && editor.hasSelection()) {
                        in.clipboard().set(editor.selectedText());
                        editor.backspace();
                        edited();
                    }
                }
                case GLFW.GLFW_KEY_V -> {
                    if (stroke.ctrl()) {
                        editor.insert(oneLine(in.clipboard().get()));
                        edited();
                    }
                }
                default -> { }
            }
        }

        /*
         * Typed characters come from the character callback, which has already applied the
         * layout and the modifiers. Control chords are filtered out there rather than here:
         * ctrl-V produces no character on any platform this runs on.
         */
        if (!in.typed().isEmpty()) {
            editor.insert(in.typed());
            edited();
        }

        if (submitted && onSubmit != null) {
            onSubmit.accept(text());
        } else if (cancelled && onCancel != null) {
            onCancel.run();
        }
        return took || !in.keys().isEmpty() || !in.typed().isEmpty();
    }

    private void edited() {
        lastEditAt = System.currentTimeMillis();
    }

    private static boolean shiftHeld(UiInput in) {
        for (KeyStroke stroke : in.keys()) {
            if (stroke.shift()) {
                return true;
            }
        }
        return false;
    }

    /** A pasted block becomes one line, since a field that cannot show a newline should not hold one. */
    private static String oneLine(String pasted) {
        return pasted == null ? "" : pasted.replace('\n', ' ').replace('\r', ' ');
    }

    // ===============================================================
    // Drawing
    // ===============================================================

    /**
     * Draws the box, the selection, the text and the caret.
     *
     * <p>The scroll window is recomputed here rather than on edit, because how much fits
     * depends on the width it is drawn at, and that is not known until now.
     */
    @Override
    public void render(UiBuilder ui) {
        Rect box = bounds();
        float x = box.x();
        float y = box.y();
        float w = box.width();
        float h = box.height();
        ui.rect(x, y, w, h, 0.0f, 0.0f, 0.0f, focused ? 0.72f : 0.5f);

        float inner = w - PADDING * 2.0f;
        String all = editor.text();
        scrollFrom = Math.min(scrollFrom, editor.caret());
        while (widthOf(ui, all.substring(scrollFrom, editor.caret())) > inner && scrollFrom < editor.caret()) {
            scrollFrom++;
        }

        int visibleTo = all.length();
        while (visibleTo > scrollFrom && widthOf(ui, all.substring(scrollFrom, visibleTo)) > inner) {
            visibleTo--;
        }
        String visible = all.substring(scrollFrom, visibleTo);

        float textX = x + PADDING;
        float textY = y + (h - ui.lineHeight(scale)) * 0.5f;

        if (editor.hasSelection()) {
            int from = Math.max(editor.selectionStart(), scrollFrom);
            int to = Math.min(editor.selectionEnd(), visibleTo);
            if (to > from) {
                float left = textX + widthOf(ui, all.substring(scrollFrom, from));
                float width = widthOf(ui, all.substring(from, to));
                ui.rect(left, textY, width, ui.lineHeight(scale), 0.25f, 0.45f, 0.9f, 0.6f);
            }
        }

        ui.text(visible, textX, textY, scale, 1.0f, 1.0f, 1.0f, 1.0f);

        /* Blinking, and reset on every edit: a caret that vanishes as you type reads as lag. */
        boolean lit = (System.currentTimeMillis() - lastEditAt) % (CARET_BLINK_MS * 2) < CARET_BLINK_MS;
        if (focused && lit) {
            float caretX = textX + widthOf(ui, all.substring(scrollFrom,
                    Math.max(scrollFrom, Math.min(editor.caret(), visibleTo))));
            ui.rect(caretX, textY, 1.0f, ui.lineHeight(scale), 1.0f, 1.0f, 1.0f, 0.9f);
        }
    }

    /** Turns an x in pixels into the caret index nearest it. */
    private int indexAt(UiBuilder ui, float mouseX, float boxX) {
        String all = editor.text();
        float target = mouseX - (boxX + PADDING);
        int best = scrollFrom;
        float bestDistance = Float.MAX_VALUE;
        for (int i = scrollFrom; i <= all.length(); i++) {
            float distance = Math.abs(widthOf(ui, all.substring(scrollFrom, i)) - target);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = i;
            }
        }
        return best;
    }

    private float widthOf(UiBuilder ui, String text) {
        return ui.textWidth(text, scale);
    }
}
