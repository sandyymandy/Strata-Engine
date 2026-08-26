package engine.strata.client.ui.hud;

import engine.strata.client.ui.KeyStroke;
import engine.strata.client.ui.Panel;
import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.layout.Anchor;
import engine.strata.client.ui.layout.Rect;
import engine.strata.client.ui.widget.TextField;
import engine.strata.common.network.Chat;
import engine.strata.common.network.context.ChatSink;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;

// ===============================================================
// ChatHud
// ===============================================================

/**
 * What has been said, and a {@link TextField} to say something with.
 *
 * <p>Holds no connection. It is told what arrives, and it hands a finished line to whoever
 * placed it &mdash; which keeps a UI class out of deciding whether something is a command.
 *
 * <p>Opening, sending and closing are Enter, Enter and Escape, and none of the three is a
 * binding. They are the widget's contract rather than the player's preference: a
 * rebindable send is a way to build a box that cannot be submitted.
 */
public final class ChatHud implements ChatSink, Panel {

    /** Lines kept. Beyond this the oldest is dropped; there is no scrollback yet. */
    private static final int HISTORY = 64;

    /** Lines shown while chat is closed, most recent last. */
    private static final int VISIBLE_WHEN_CLOSED = 8;

    /** How long a line stays on screen once chat is closed. */
    private static final long FADE_AFTER_MS = 10_000;

    private static final float SCALE = 1.0f;
    private static final float MARGIN = 8.0f;
    private static final float BOX_HEIGHT = 18.0f;

    private final Deque<Line> lines = new ArrayDeque<>();
    private final TextField field = new TextField(Chat.MAX_LENGTH, SCALE);

    /** Where a finished line goes. Set by the client, which owns the connection. */
    private final Consumer<String> onSubmit;

    private boolean open;

    private record Line(String text, float r, float g, float b, long at) {
    }

    public ChatHud(Consumer<String> onSubmit) {
        this.onSubmit = onSubmit;
        field.onSubmit(this::send).onCancel(this::close);
    }

    private void send(String typed) {
        String line = Chat.sanitise(typed);
        close();
        if (!line.isEmpty()) {
            onSubmit.accept(line);
        }
    }

    /**
     * Where the box sits, at any resolution.
     *
     * <p>An anchor and an offset rather than four subtractions that each have to know the
     * screen height &mdash; which is what this was, and what made the widget only ever
     * able to be the chat box.
     */
    private Rect boxAt(UiBuilder ui) {
        return Anchor.BOTTOM_LEFT.place(ui.screen(),
                ui.screenWidth() * 0.7f, BOX_HEIGHT, MARGIN, MARGIN);
    }

    // ===============================================================
    // What arrives
    // ===============================================================

    @Override
    public void said(String sender, String text) {
        add("<" + sender + "> " + text, 1.0f, 1.0f, 1.0f);
    }

    @Override
    public void system(String text) {
        add(text, 1.0f, 0.85f, 0.4f);
    }

    private void add(String text, float r, float g, float b) {
        lines.addLast(new Line(text, r, g, b, System.currentTimeMillis()));
        while (lines.size() > HISTORY) {
            lines.removeFirst();
        }
    }

    // ===============================================================
    // Opening and closing
    // ===============================================================

    public boolean isOpen() {
        return open;
    }

    public void open() {
        open = true;
        field.clear();
        field.setFocused(true);
    }

    public void close() {
        open = false;
        field.clear();
        field.setFocused(false);
    }

    /**
     * Opening happens here rather than in the client, and that is not a preference: the
     * stroke that opens the box is in the same frame's input as everything else, so a
     * client that opened on Enter would hand the box an Enter it had already used &mdash;
     * the field would read it as submit and close again before anything was drawn.
     * Consuming it in one place is what stops that.
     *
     * <p>The field reports Enter and Escape rather than acting on them, because what they
     * mean belongs to whatever placed it. Here they send and cancel.
     */
    @Override
    public void input(UiInput in, UiBuilder ui) {
        if (!open) {
            for (KeyStroke stroke : in.keys()) {
                if (stroke.key() == GLFW.GLFW_KEY_ENTER
                        || stroke.key() == GLFW.GLFW_KEY_KP_ENTER) {
                    open();
                    return;
                }
            }
            return;
        }
        field.layout(boxAt(ui));
        field.handle(in, ui);
    }

    // ===============================================================
    // Drawing
    // ===============================================================

    /**
     * Closed, it shows only what is recent, so chat does not sit permanently over the
     * world. Open, it shows the history and stops fading &mdash; somebody reading is the
     * one case where a message disappearing on a timer is wrong.
     */
    @Override
    public void render(UiBuilder ui) {
        float lineHeight = ui.lineHeight(SCALE);
        float bottom = open ? boxAt(ui).y() - MARGIN * 0.5f : ui.screenHeight() - MARGIN;

        int shown = 0;
        int limit = open ? HISTORY : VISIBLE_WHEN_CLOSED;
        long now = System.currentTimeMillis();

        Line[] recent = lines.toArray(new Line[0]);
        for (int i = recent.length - 1; i >= 0 && shown < limit; i--) {
            Line line = recent[i];
            if (!open && now - line.at() > FADE_AFTER_MS) {
                break;
            }
            float y = bottom - lineHeight * (shown + 1);
            if (y < 0) {
                break;
            }
            ui.rect(MARGIN - 2.0f, y - 1.0f, ui.screenWidth() * 0.45f, lineHeight,
                    0.0f, 0.0f, 0.0f, 0.35f);
            ui.text(line.text(), MARGIN, y, SCALE, line.r(), line.g(), line.b(), 1.0f);
            shown++;
        }

        if (open) {
            field.layout(boxAt(ui));
            field.render(ui);
        }
    }
}
