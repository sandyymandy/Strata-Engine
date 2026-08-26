package engine.strata.common.entity.anim;

// ===============================================================
// GraphState
// ===============================================================

/**
 * One state a layer may be in.
 *
 * <p>Names a clip, or a blend space, and never both. Everything else here is about
 * how that clip is played rather than which one it is, which is why a blend space
 * slots in without the rest of the graph changing: a state is asked what to play
 * and answers, and the shape of the answer is its own business.
 *
 * <h2>The duration is declared, and checked</h2>
 *
 * <p>The server needs to know how long a non-looping state lasts &mdash; when it
 * ends, so it can decide what follows &mdash; and the server has no business
 * parsing keyframes. So the graph carries the duration as authored metadata, and
 * the client, which <em>does</em> load the clip, checks the two agree and
 * complains loudly when they do not. A graph that has drifted from its clips is
 * otherwise a desync that shows up as an animation ending at a different moment on
 * each side.
 *
 * @param name     what transitions name this state by.
 * @param clip     the clip to play, or {@code null} when {@code blend} is set.
 * @param blend    the blend space to play, or {@code null} when {@code clip} is set.
 * @param loop     what happens when the clip reaches its end.
 * @param speed    a multiplier on playback, so one clip can serve a walk and a jog.
 * @param duration how long this state lasts in seconds, as authored; {@code 0} when
 *                 the graph does not say and nothing needs to know.
 * @param derived  {@code true} when a client can work this state out for itself
 *                 from data it already holds, so it need never be replicated. Read
 *                 by §9 and by nothing yet; authored from version 1, because adding
 *                 it later means re-authoring every graph.
 */
public record GraphState(
        String name,
        String clip,
        BlendSpace blend,
        LoopMode loop,
        float speed,
        float duration,
        boolean derived) {

    /**
     * What a state does when its clip runs out.
     *
     * <p>Restated here rather than borrowed from the clip format, because that one
     * lives under {@code client.render} and this must not see it. Two enums with
     * the same three constants is the price of the boundary, and it is a low one:
     * the alternative is a state machine that could reach a keyframe.
     */
    public enum LoopMode {

        /** Play once and stop contributing. */
        ONCE,

        /** Wrap and keep going. */
        LOOP,

        /** Play once and hold the final pose. */
        HOLD
    }

    /** @return {@code true} when this state plays a blend space rather than one clip. */
    public boolean isBlended() {
        return blend != null;
    }
}
