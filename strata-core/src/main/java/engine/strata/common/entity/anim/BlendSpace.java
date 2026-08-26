package engine.strata.common.entity.anim;

import java.util.List;

// ===============================================================
// BlendSpace
// ===============================================================

/**
 * Several clips mixed by one or two parameters.
 *
 * <p>Idle to walk to run driven by {@code speed} is the case this exists for, and
 * it is not the same thing as three states with transitions between them. A
 * transition crossfades over a fixed duration regardless of what the parameter is
 * doing; a blend space is a continuous function of it, so a character accelerating
 * through a walk reaches a run by degrees rather than by a two-hundred-millisecond
 * fade that started whenever a threshold happened to be crossed.
 *
 * <p>A blend space is a {@link GraphState}, not a thing beside one, so transitions
 * treat it like any other state and nothing else in the graph has to know which
 * kind it is looking at.
 *
 * <h2>Two dimensions, and what the second one costs</h2>
 *
 * <p>The one-dimensional case is exact: the two points either side of the
 * parameter, weighted by where between them it falls. Outside the range, the
 * nearest end takes the whole weight.
 *
 * <p>The two-dimensional case is <b>inverse square distance over every point</b>,
 * which is an approximation and is chosen because it is one an author can predict.
 * Triangulating the samples gives exact barycentric weights, and gives them over a
 * triangulation nobody authored and cannot see &mdash; so moving one point
 * silently changes the blend somewhere else entirely. This scheme is smooth, has
 * no hidden structure, and reproduces the exact clip whenever the parameters land
 * on a sample.
 *
 * @param parameterX the parameter driving the first axis.
 * @param parameterY the parameter driving the second, or {@code null} for a
 *                   one-dimensional space.
 * @param points     the samples, ordered by {@code x} for the one-dimensional case.
 */
public record BlendSpace(String parameterX, String parameterY, List<Point> points) {

    /**
     * One clip and where in the space it sits.
     *
     * @param clip the clip name, resolved by the client against its own library.
     * @param x    where on the first axis.
     * @param y    where on the second; ignored in a one-dimensional space.
     */
    public record Point(String clip, float x, float y) {
    }

    /** How close two positions must be to count as the same point. */
    private static final float EPSILON = 1.0e-6f;

    public BlendSpace {
        points = List.copyOf(points);
    }

    /** @return {@code true} when a second parameter drives this space. */
    public boolean isTwoDimensional() {
        return parameterY != null;
    }

    /**
     * Weights every point for the current parameter values.
     *
     * <p>The weights sum to one and are indexed as {@link #points} is, so a caller
     * samples each clip whose weight is non-zero and adds it in at that weight.
     * Most are zero: the one-dimensional case has at most two that are not.
     *
     * @param parameters the entity's current parameter values.
     * @param out        receives one weight per point; must be at least that long.
     */
    public void weigh(Parameters parameters, float[] out) {
        int count = points.size();
        for (int i = 0; i < count; i++) {
            out[i] = 0.0f;
        }
        if (count == 0) {
            return;
        }
        if (count == 1) {
            out[0] = 1.0f;
            return;
        }

        float x = parameters.floatValue(parameterX);
        if (isTwoDimensional()) {
            weighByDistance(x, parameters.floatValue(parameterY), out);
        } else {
            weighLinear(x, out);
        }
    }

    /**
     * The exact one-dimensional case: the two points either side, weighted by where
     * between them the parameter falls.
     *
     * <p>Points are ordered by {@code x} at load, so this is a walk rather than a
     * search and the ends are the first and last entries.
     */
    private void weighLinear(float x, float[] out) {
        int count = points.size();

        if (x <= points.get(0).x()) {
            out[0] = 1.0f;
            return;
        }
        if (x >= points.get(count - 1).x()) {
            out[count - 1] = 1.0f;
            return;
        }

        for (int i = 0; i < count - 1; i++) {
            float low = points.get(i).x();
            float high = points.get(i + 1).x();
            if (x >= low && x <= high) {
                float span = high - low;
                float alpha = span <= EPSILON ? 0.0f : (x - low) / span;
                out[i] = 1.0f - alpha;
                out[i + 1] = alpha;
                return;
            }
        }
        out[count - 1] = 1.0f;
    }

    /**
     * The two-dimensional case: inverse square distance, normalised.
     *
     * <p>Landing exactly on a point gives that point the whole weight rather than
     * dividing by nothing, which is both the right answer and the guard against
     * the singularity.
     */
    private void weighByDistance(float x, float y, float[] out) {
        int count = points.size();
        float total = 0.0f;

        for (int i = 0; i < count; i++) {
            Point point = points.get(i);
            float dx = x - point.x();
            float dy = y - point.y();
            float distanceSquared = dx * dx + dy * dy;

            if (distanceSquared <= EPSILON) {
                for (int j = 0; j < count; j++) {
                    out[j] = 0.0f;
                }
                out[i] = 1.0f;
                return;
            }
            out[i] = 1.0f / distanceSquared;
            total += out[i];
        }

        for (int i = 0; i < count; i++) {
            out[i] /= total;
        }
    }
}
