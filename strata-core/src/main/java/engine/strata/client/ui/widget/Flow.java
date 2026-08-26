package engine.strata.client.ui.widget;

import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.UiInput;
import engine.strata.client.ui.layout.Align;
import engine.strata.client.ui.layout.Insets;
import engine.strata.client.ui.layout.Rect;
import java.util.ArrayList;
import java.util.List;

// ===============================================================
// Flow
// ===============================================================

/**
 * A container that lays its children out along one axis, sharing out what is left over.
 *
 * <p>All of it is arithmetic on rectangles, which is why it is worth building properly:
 * it is the most testable part of a UI and the least pleasant to debug by eye.
 */
public final class Flow extends Widget {

    /** Which way children are placed. */
    public enum Direction {
        ROW,
        COLUMN
    }

    private final Direction direction;
    private final List<Widget> children = new ArrayList<>();

    private float spacing;
    private Insets padding = Insets.NONE;
    private Align along = Align.START;
    private Align across = Align.START;
    private boolean wrap;

    private Flow(Direction direction) {
        this.direction = direction;
    }

    public static Flow row() {
        return new Flow(Direction.ROW);
    }

    public static Flow column() {
        return new Flow(Direction.COLUMN);
    }

    // ===============================================================
    // Declaring
    // ===============================================================

    public Flow add(Widget child) {
        children.add(child);
        return this;
    }

    public Flow spacing(float spacing) {
        this.spacing = spacing;
        return this;
    }

    public Flow padding(Insets padding) {
        this.padding = padding;
        return this;
    }

    /** Where the leftover space goes along the flow's own axis. */
    public Flow along(Align along) {
        this.along = along;
        return this;
    }

    /** How children are placed across it, {@link Align#STRETCH} filling the width. */
    public Flow across(Align across) {
        this.across = across;
        return this;
    }

    /**
     * Whether children that do not fit continue on a new line.
     *
     * <p>The container's property, not a child's: a child cannot know, because it cannot
     * see its siblings or the space they left.
     */
    public Flow wrap(boolean wrap) {
        this.wrap = wrap;
        return this;
    }

    public List<Widget> children() {
        return List.copyOf(children);
    }

    // ===============================================================
    // Size
    // ===============================================================

    @Override
    public float preferredWidth(UiBuilder ui) {
        return direction == Direction.ROW
                ? sum(ui, true) + padding.horizontal()
                : largest(ui, true) + padding.horizontal();
    }

    @Override
    public float preferredHeight(UiBuilder ui) {
        return direction == Direction.COLUMN
                ? sum(ui, false) + padding.vertical()
                : largest(ui, false) + padding.vertical();
    }

    private float sum(UiBuilder ui, boolean horizontal) {
        float total = 0;
        int counted = 0;
        for (Widget child : shown()) {
            total += horizontal ? child.preferredWidth(ui) : child.preferredHeight(ui);
            counted++;
        }
        return total + Math.max(0, counted - 1) * spacing;
    }

    private float largest(UiBuilder ui, boolean horizontal) {
        float most = 0;
        for (Widget child : shown()) {
            most = Math.max(most, horizontal ? child.preferredWidth(ui) : child.preferredHeight(ui));
        }
        return most;
    }

    private List<Widget> shown() {
        List<Widget> visible = new ArrayList<>(children.size());
        for (Widget child : children) {
            if (child.visible()) {
                visible.add(child);
            }
        }
        return visible;
    }

    // ===============================================================
    // Laying out
    // ===============================================================

    /**
     * Places every child inside this box.
     *
     * <p>Needs the builder because a child's preferred size can depend on the font, and a
     * label that does not know how wide its text is cannot be laid out.
     */
    public void arrange(Rect box, UiBuilder ui) {
        layout(box);
        Rect inner = box.shrink(padding);

        List<List<Widget>> lines = wrap ? intoLines(inner, ui) : List.of(shown());
        float acrossCursor = alongIsHorizontal() ? inner.y() : inner.x();

        for (List<Widget> line : lines) {
            float lineThickness = thickest(line, ui);
            placeLine(line, inner, acrossCursor, lineThickness, ui);
            acrossCursor += lineThickness + spacing;
        }
    }

    private boolean alongIsHorizontal() {
        return direction == Direction.ROW;
    }

    /** Breaks children into lines that fit, when wrapping is on. */
    private List<List<Widget>> intoLines(Rect inner, UiBuilder ui) {
        float limit = alongIsHorizontal() ? inner.width() : inner.height();
        List<List<Widget>> lines = new ArrayList<>();
        List<Widget> line = new ArrayList<>();
        float used = 0;

        for (Widget child : shown()) {
            float size = mainSize(child, ui);
            float withIt = line.isEmpty() ? size : used + spacing + size;
            if (!line.isEmpty() && withIt > limit) {
                lines.add(line);
                line = new ArrayList<>();
                used = size;
            } else {
                used = withIt;
            }
            line.add(child);
        }
        if (!line.isEmpty()) {
            lines.add(line);
        }
        return lines;
    }

    /**
     * Places one line, sharing out slack.
     *
     * <p>Spare space goes to whoever asked to grow; a shortfall is taken from whoever
     * agreed to shrink, and never past a child's minimum. When nothing will grow, the
     * alignment decides where the leftover sits instead.
     */
    private void placeLine(List<Widget> line, Rect inner, float acrossStart,
                           float lineThickness, UiBuilder ui) {
        if (line.isEmpty()) {
            return;
        }
        float limit = alongIsHorizontal() ? inner.width() : inner.height();
        float[] sizes = new float[line.size()];
        float wanted = (line.size() - 1) * spacing;

        for (int i = 0; i < line.size(); i++) {
            sizes[i] = mainSize(line.get(i), ui);
            wanted += sizes[i];
        }

        float slack = limit - wanted;
        if (slack > 0) {
            grow(line, sizes, slack);
        } else if (slack < 0) {
            shrink(line, sizes, -slack, ui);
        }

        float used = (line.size() - 1) * spacing;
        for (float size : sizes) {
            used += size;
        }
        float leftover = Math.max(0, limit - used);
        float cursor = (alongIsHorizontal() ? inner.x() : inner.y()) + leadingSpace(leftover);
        float between = spacing + betweenSpace(leftover, line.size());

        for (int i = 0; i < line.size(); i++) {
            Widget child = line.get(i);
            float thickness = crossSize(child, ui, lineThickness);
            float acrossOffset = acrossOffset(lineThickness, thickness);

            Rect box = alongIsHorizontal()
                    ? new Rect(cursor, acrossStart + acrossOffset, sizes[i], thickness)
                    : new Rect(acrossStart + acrossOffset, cursor, thickness, sizes[i]);

            if (child instanceof Flow nested) {
                nested.arrange(box, ui);
            } else {
                child.layout(box);
            }
            cursor += sizes[i] + between;
        }
    }

    private void grow(List<Widget> line, float[] sizes, float slack) {
        float total = 0;
        for (Widget child : line) {
            total += alongIsHorizontal() ? child.growX() : child.growY();
        }
        if (total <= 0) {
            return;
        }
        for (int i = 0; i < line.size(); i++) {
            float share = alongIsHorizontal() ? line.get(i).growX() : line.get(i).growY();
            sizes[i] += slack * (share / total);
        }
    }

    private void shrink(List<Widget> line, float[] sizes, float over, UiBuilder ui) {
        float total = 0;
        for (Widget child : line) {
            total += alongIsHorizontal() ? child.shrinkX() : child.shrinkY();
        }
        if (total <= 0) {
            return;
        }
        for (int i = 0; i < line.size(); i++) {
            Widget child = line.get(i);
            float share = alongIsHorizontal() ? child.shrinkX() : child.shrinkY();
            float floor = alongIsHorizontal() ? child.minimumWidth(ui) : child.minimumHeight(ui);
            sizes[i] = Math.max(floor, sizes[i] - over * (share / total));
        }
    }

    private float leadingSpace(float leftover) {
        return switch (along) {
            case CENTRE -> leftover / 2.0f;
            case END -> leftover;
            default -> 0;
        };
    }

    private float betweenSpace(float leftover, int count) {
        return along == Align.SPACE_BETWEEN && count > 1 ? leftover / (count - 1) : 0;
    }

    private float acrossOffset(float lineThickness, float childThickness) {
        return switch (across) {
            case CENTRE -> (lineThickness - childThickness) / 2.0f;
            case END -> lineThickness - childThickness;
            default -> 0;
        };
    }

    private float mainSize(Widget child, UiBuilder ui) {
        return alongIsHorizontal() ? child.preferredWidth(ui) : child.preferredHeight(ui);
    }

    private float crossSize(Widget child, UiBuilder ui, float lineThickness) {
        if (across == Align.STRETCH) {
            return lineThickness;
        }
        return alongIsHorizontal() ? child.preferredHeight(ui) : child.preferredWidth(ui);
    }

    private float thickest(List<Widget> line, UiBuilder ui) {
        float most = 0;
        for (Widget child : line) {
            most = Math.max(most,
                    alongIsHorizontal() ? child.preferredHeight(ui) : child.preferredWidth(ui));
        }
        return most;
    }

    // ===============================================================
    // Behaviour
    // ===============================================================

    @Override
    public void render(UiBuilder ui) {
        for (Widget child : shown()) {
            child.render(ui);
        }
    }

    /** Front to back, so a child drawn on top is also the one that takes the click. */
    @Override
    public boolean handle(UiInput in, UiBuilder ui) {
        List<Widget> visible = shown();
        for (int i = visible.size() - 1; i >= 0; i--) {
            Widget child = visible.get(i);
            if (child.enabled() && child.handle(in, ui)) {
                return true;
            }
        }
        return false;
    }
}
