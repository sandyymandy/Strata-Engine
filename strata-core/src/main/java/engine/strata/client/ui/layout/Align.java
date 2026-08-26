package engine.strata.client.ui.layout;

// ===============================================================
// Align
// ===============================================================

/** Where the leftover space goes along an axis. */
public enum Align {

    /** All of it after the children. */
    START,

    /** Half before, half after. */
    CENTRE,

    /** All of it before them. */
    END,

    /** Shared between the children, none at the ends. */
    SPACE_BETWEEN,

    /** Children fill the axis; only meaningful across a flow, not along it. */
    STRETCH
}
