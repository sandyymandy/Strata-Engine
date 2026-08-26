package engine.strata.common.entity.anim.format;

// ===============================================================
// AnimationGraphException
// ===============================================================

/**
 * A graph that cannot be used as authored.
 *
 * <p>Thrown rather than logged, because every condition that raises one is silent
 * at runtime: a transition to a misspelled state simply never fires, and what
 * comes back is "the attack animation doesn't play sometimes" a week later. Every
 * message names the file, the layer and the offending name.
 */
public class AnimationGraphException extends RuntimeException {

    public AnimationGraphException(String message) {
        super(message);
    }

    public AnimationGraphException(String message, Throwable cause) {
        super(message, cause);
    }
}
