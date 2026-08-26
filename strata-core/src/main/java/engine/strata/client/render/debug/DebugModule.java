package engine.strata.client.render.debug;

import java.util.List;
import java.util.function.Supplier;

// ===============================================================
// DebugModule
// ===============================================================

/**
 * A single named, independently toggleable debug information source.
 *
 * <p>Each module owns a {@link Supplier} that produces a list of display lines
 * on demand. The supplier is only called when the module is
 * {@link #isEnabled() enabled}, so modules whose data is expensive to collect
 * cost nothing when off.
 *
 * <p>Modules are registered with {@link DebugHud} and can be toggled at
 * runtime via {@link #setEnabled(boolean)} or {@link #toggle()}.
 */
public final class DebugModule {

    private final String id;
    private final String displayName;
    private final Supplier<List<String>> linesSupplier;
    private boolean enabled;

    // ===============================================================
    // Construction
    // ===============================================================

    /**
     * @param id            a short machine-readable identifier, e.g. {@code "chunk"}.
     * @param displayName   a human-readable name shown in the module list.
     * @param linesSupplier produces the info lines when the module is enabled.
     * @param enabledByDefault whether the module starts enabled.
     */
    public DebugModule(String id, String displayName,
                       Supplier<List<String>> linesSupplier,
                       boolean enabledByDefault) {
        this.id             = id;
        this.displayName    = displayName;
        this.linesSupplier  = linesSupplier;
        this.enabled        = enabledByDefault;
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    public String getId()          { return id; }
    public String getDisplayName() { return displayName; }
    public boolean isEnabled()     { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public void toggle() { this.enabled = !this.enabled; }

    /**
     * @return the current info lines, or an empty list when disabled or when
     *         the supplier returns {@code null}.
     */
    public List<String> lines() {
        if (!enabled) return List.of();
        List<String> result = linesSupplier.get();
        return result != null ? result : List.of();
    }
}
