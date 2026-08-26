package engine.strata.client.ui.widget;

import engine.strata.client.ui.KeyStroke;
import engine.strata.client.ui.Panel;
import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.layout.Rect;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

// ===============================================================
// Screen
// ===============================================================

/**
 * A panel made of widgets: it lays them out, gives them input in order, and owns focus.
 *
 * <p><strong>Focus belongs here rather than to the widgets.</strong> Two of them each
 * believing they have it is the bug this arrangement makes impossible, and clicking into
 * one has to agree with tabbing to another about which is current.
 */
public abstract class Screen implements Panel {

    private final Flow root;
    private final List<Widget> focusOrder = new ArrayList<>();

    private int focused = -1;
    private int laidOutWidth;
    private int laidOutHeight;

    protected Screen(Flow root) {
        this.root = root;
    }

    public Flow root() {
        return root;
    }

    /**
     * Declares the order Tab walks in.
     *
     * <p>Given rather than discovered from the tree, because reading order is a decision:
     * the order widgets were added is usually right and is not always, and a screen that
     * cannot say so is one whose keyboard order has to be fixed by rearranging its layout.
     */
    protected void focusOrder(Widget... widgets) {
        focusOrder.clear();
        for (Widget widget : widgets) {
            if (widget.focusable()) {
                focusOrder.add(widget);
            }
        }
    }

    // ===============================================================
    // The frame
    // ===============================================================

    @Override
    public void input(UiInput in, UiBuilder ui) {
        relayoutIfResized(in, ui);

        for (KeyStroke stroke : in.keys()) {
            if (stroke.key() == GLFW.GLFW_KEY_TAB) {
                moveFocus(stroke.shift() ? -1 : 1);
            }
        }
        /*
         * A press anywhere takes focus off whatever had it, so clicking the background is
         * a way to leave a field rather than something that leaves it half-focused.
         */
        if (in.mousePressed()) {
            focusAt(in.mouseX(), in.mouseY());
        }
        root.handle(in, ui);
    }

    @Override
    public void render(UiBuilder ui) {
        root.render(ui);
    }

    /**
     * Lays out when the surface changes size, and not every frame.
     *
     * <p>Arranging is cheap but not free, and doing it per frame means a widget cannot
     * hold anything derived from its box &mdash; a scroll offset, a caret's column
     * &mdash; without recomputing it constantly.
     */
    private void relayoutIfResized(UiInput in, UiBuilder ui) {
        if (in.screenWidth() == laidOutWidth && in.screenHeight() == laidOutHeight) {
            return;
        }
        laidOutWidth = in.screenWidth();
        laidOutHeight = in.screenHeight();
        root.arrange(layoutArea(ui), ui);
    }

    /** @return the box the root fills. The whole surface unless a screen says otherwise. */
    protected Rect layoutArea(UiBuilder ui) {
        return ui.screen();
    }

    /** Forces a fresh arrangement, for a screen that changed its own contents. */
    protected void invalidateLayout() {
        laidOutWidth = -1;
        laidOutHeight = -1;
    }

    // ===============================================================
    // Focus
    // ===============================================================

    public Widget focusedWidget() {
        return focused >= 0 && focused < focusOrder.size() ? focusOrder.get(focused) : null;
    }

    public void focus(Widget widget) {
        int index = focusOrder.indexOf(widget);
        setFocus(index);
    }

    private void focusAt(float x, float y) {
        for (int i = 0; i < focusOrder.size(); i++) {
            Widget widget = focusOrder.get(i);
            if (widget.visible() && widget.enabled() && widget.bounds().contains(x, y)) {
                setFocus(i);
                return;
            }
        }
        setFocus(-1);
    }

    /** Skips what cannot take focus now, and wraps, so Tab never dead-ends. */
    private void moveFocus(int step) {
        if (focusOrder.isEmpty()) {
            return;
        }
        int at = focused;
        for (int tried = 0; tried < focusOrder.size(); tried++) {
            at = Math.floorMod(at + step, focusOrder.size());
            Widget candidate = focusOrder.get(at);
            if (candidate.visible() && candidate.enabled()) {
                setFocus(at);
                return;
            }
        }
    }

    private void setFocus(int index) {
        if (index == focused) {
            return;
        }
        Widget previous = focusedWidget();
        focused = index;
        if (previous != null) {
            previous.onFocusChanged(false);
        }
        Widget current = focusedWidget();
        if (current != null) {
            current.onFocusChanged(true);
        }
    }
}
