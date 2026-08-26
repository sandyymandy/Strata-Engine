package engine.strata.client.ui.widget;

import engine.strata.client.ui.UiBuilder;
import engine.strata.client.ui.layout.Align;
import engine.strata.client.ui.layout.Insets;
import engine.strata.client.ui.layout.Rect;
import engine.strata.client.ui.widget.Flow;
import engine.strata.client.ui.widget.Widget;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// FlowTest
// ===============================================================

/**
 * The layout engine, which is arithmetic on rectangles and nothing else.
 *
 * <p>No window and no font: {@link Flow} only passes the builder through to its children,
 * so children with fixed sizes never look at it. That is what makes the most fiddly part
 * of a UI checkable rather than something to squint at.
 */
final class FlowTest {

    private static final float TOLERANCE = 0.001f;

    /** A child of a known size, which is all the layout ever asks. */
    private static final class Box extends Widget {

        private final float width;
        private final float height;
        private float floor;

        Box(float width, float height) {
            this.width = width;
            this.height = height;
        }

        Box minimum(float floor) {
            this.floor = floor;
            return this;
        }

        @Override public float preferredWidth(UiBuilder ui) {
            return width;
        }

        @Override public float preferredHeight(UiBuilder ui) {
            return height;
        }

        @Override public float minimumWidth(UiBuilder ui) {
            return floor;
        }

        @Override public void render(UiBuilder ui) {
        }
    }

    private static Rect screen(float width, float height) {
        return new Rect(0, 0, width, height);
    }

    // ===============================================================
    // Placing
    // ===============================================================

    @Test
    void aRowPlacesChildrenLeftToRightWithSpacing() {
        Box first = new Box(20, 10);
        Box second = new Box(30, 10);
        Flow row = Flow.row().spacing(5).add(first).add(second);

        row.arrange(screen(200, 50), null);

        assertEquals(0, first.bounds().x(), TOLERANCE);
        assertEquals(25, second.bounds().x(), TOLERANCE, "the second sits past the first plus spacing");
        assertEquals(20, first.bounds().width(), TOLERANCE);
    }

    @Test
    void aColumnDoesTheSameDownwards() {
        Box first = new Box(20, 10);
        Box second = new Box(20, 15);
        Flow column = Flow.column().spacing(4).add(first).add(second);

        column.arrange(screen(200, 100), null);

        assertEquals(0, first.bounds().y(), TOLERANCE);
        assertEquals(14, second.bounds().y(), TOLERANCE);
    }

    @Test
    void paddingInsetsTheContent() {
        Box only = new Box(20, 10);
        Flow row = Flow.row().padding(Insets.all(8)).add(only);

        row.arrange(screen(200, 50), null);

        assertEquals(8, only.bounds().x(), TOLERANCE);
        assertEquals(8, only.bounds().y(), TOLERANCE);
    }

    @Test
    void anInvisibleChildTakesNoSpace() {
        Box hidden = new Box(50, 10);
        Box shown = new Box(20, 10);
        hidden.visible(false);
        Flow row = Flow.row().spacing(5).add(hidden).add(shown);

        row.arrange(screen(200, 50), null);

        assertEquals(0, shown.bounds().x(), TOLERANCE,
                "a hidden child should not leave a gap where it would have been");
    }

    // ===============================================================
    // Slack
    // ===============================================================

    @Test
    void spareSpaceGoesToWhoeverAskedToGrow() {
        Box fixed = new Box(20, 10);
        Box stretchy = new Box(20, 10);
        stretchy.grow(1, 0);
        Flow row = Flow.row().add(fixed).add(stretchy);

        row.arrange(screen(100, 50), null);

        assertEquals(20, fixed.bounds().width(), TOLERANCE, "a child that does not grow keeps its size");
        assertEquals(80, stretchy.bounds().width(), TOLERANCE, "the rest went to the one that grows");
    }

    @Test
    void slackIsSharedInProportionToTheWeights() {
        Box one = new Box(0, 10);
        Box three = new Box(0, 10);
        one.grow(1, 0);
        three.grow(3, 0);
        Flow row = Flow.row().add(one).add(three);

        row.arrange(screen(100, 50), null);

        assertEquals(25, one.bounds().width(), TOLERANCE);
        assertEquals(75, three.bounds().width(), TOLERANCE);
    }

    /**
     * Growing and shrinking are separate numbers: the field takes the spare width and the
     * button does not, but under pressure the field is the one that gives way.
     */
    @Test
    void aShortfallIsTakenFromWhoeverAgreedToShrink() {
        Box firm = new Box(60, 10);
        Box giving = new Box(60, 10);
        firm.shrink(0, 0);
        Flow row = Flow.row().add(firm).add(giving);

        row.arrange(screen(100, 50), null);

        assertEquals(60, firm.bounds().width(), TOLERANCE, "a child that refuses to shrink keeps its size");
        assertEquals(40, giving.bounds().width(), TOLERANCE);
    }

    @Test
    void shrinkingStopsAtAChildsMinimum() {
        Box floored = new Box(60, 10).minimum(50);
        Flow row = Flow.row().add(floored);

        row.arrange(screen(20, 50), null);

        assertEquals(50, floored.bounds().width(), TOLERANCE,
                "squeezed past its minimum a widget stops being usable");
    }

    // ===============================================================
    // Alignment
    // ===============================================================

    @Test
    void withNothingGrowingTheAlignmentDecidesWhereTheLeftoverSits() {
        Box centred = new Box(20, 10);
        Flow row = Flow.row().along(Align.CENTRE).add(centred);
        row.arrange(screen(100, 50), null);
        assertEquals(40, centred.bounds().x(), TOLERANCE);

        Box ended = new Box(20, 10);
        Flow toEnd = Flow.row().along(Align.END).add(ended);
        toEnd.arrange(screen(100, 50), null);
        assertEquals(80, ended.bounds().x(), TOLERANCE);
    }

    @Test
    void spaceBetweenPutsTheGapBetweenChildrenAndNotAtTheEnds() {
        Box first = new Box(20, 10);
        Box second = new Box(20, 10);
        Flow row = Flow.row().along(Align.SPACE_BETWEEN).add(first).add(second);

        row.arrange(screen(100, 50), null);

        assertEquals(0, first.bounds().x(), TOLERANCE);
        assertEquals(80, second.bounds().x(), TOLERANCE);
    }

    @Test
    void acrossTheFlowChildrenCanBeCentredOrStretched() {
        Box centred = new Box(20, 10);
        Flow row = Flow.row().across(Align.CENTRE).add(centred);
        row.arrange(screen(100, 10), null);
        assertEquals(0, centred.bounds().y(), TOLERANCE);

        Box stretched = new Box(20, 10);
        Box tall = new Box(20, 30);
        Flow stretching = Flow.row().across(Align.STRETCH).add(stretched).add(tall);
        stretching.arrange(screen(100, 50), null);
        assertEquals(30, stretched.bounds().height(), TOLERANCE,
                "stretching fills the line's thickness, which the tallest child sets");
    }

    // ===============================================================
    // Wrapping
    // ===============================================================

    @Test
    void childrenThatDoNotFitContinueOnANewLine() {
        Box first = new Box(60, 10);
        Box second = new Box(60, 10);
        Flow row = Flow.row().wrap(true).add(first).add(second);

        row.arrange(screen(100, 100), null);

        assertEquals(0, first.bounds().y(), TOLERANCE);
        assertTrue(second.bounds().y() > first.bounds().y(),
                "the second did not fit and should have gone below: " + second.bounds());
        assertEquals(0, second.bounds().x(), TOLERANCE, "a wrapped line starts at the beginning");
    }

    // ===============================================================
    // Nesting
    // ===============================================================

    @Test
    void aNestedFlowLaysOutItsOwnChildren() {
        Box inner = new Box(20, 10);
        Flow nested = Flow.row().padding(Insets.all(5)).add(inner);
        Flow outer = Flow.column().padding(Insets.all(10)).add(nested);

        outer.arrange(screen(200, 100), null);

        assertEquals(15, inner.bounds().x(), TOLERANCE,
                "the child sits inside both paddings, not just the outer one");
    }

    @Test
    void aFlowReportsWhatItsChildrenNeed() {
        Flow row = Flow.row().spacing(5).padding(Insets.all(4))
                .add(new Box(20, 10)).add(new Box(30, 12));

        assertEquals(63, row.preferredWidth(null), TOLERANCE, "20 + 5 + 30 plus 4 either side");
        assertEquals(20, row.preferredHeight(null), TOLERANCE, "the tallest child plus padding");
    }
}
