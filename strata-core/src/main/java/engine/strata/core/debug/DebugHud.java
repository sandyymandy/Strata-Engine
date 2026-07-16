package engine.strata.core.debug;

import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// DebugHud
// ===============================================================

/**
 * Modular debug information system for the StrataEngine client.
 *
 * <p>The HUD owns a registry of {@link DebugModule}s, each of which is an
 * independently toggleable source of diagnostic lines (chunk stats, render
 * stats, physics info, world info, etc.). Modules can be enabled or disabled
 * at runtime individually or all at once, and the full HUD can be toggled
 * with a single flag.
 *
 * <h3>Usage</h3>
 * <ol>
 *   <li>Construct {@code DebugHud}, then call {@link #register} to add
 *       modules.</li>
 *   <li>Call {@link #tick()} once per game tick (or per frame) to handle
 *       periodic log output.</li>
 *   <li>Call {@link #toggleModule(String)} from input keybinds to flip
 *       individual modules.</li>
 *   <li>Call {@link #lines()} to get the current display lines for an overlay
 *       renderer (future 2-D HUD pass).</li>
 * </ol>
 *
 * <h3>Registered module ids (built-in)</h3>
 * <ul>
 *   <li>{@code "world"}   — position, chunk, biome info.</li>
 *   <li>{@code "render"}  — FPS, chunks rendered/culled, GPU memory.</li>
 *   <li>{@code "chunk"}   — meshing queue, upload queue, total chunks/regions.</li>
 *   <li>{@code "physics"} — active bodies, constraint count, sub-step time.</li>
 * </ul>
 * Additional modules can be registered by plugins or subsystems with
 * {@link #register(DebugModule)}.
 */
public final class DebugHud {

    private static final Logger LOG = CoreLogger.get(DebugHud.class);

    /** Minimum millis between periodic log dumps when debug is enabled. */
    private static final long LOG_INTERVAL_MS = 2_000L;

    private final Map<String, DebugModule> modules = new LinkedHashMap<>();

    private boolean visible = false;
    private long lastLogMs  = 0L;

    // ===============================================================
    // Module Registry
    // ===============================================================

    /**
     * Registers a module. If a module with the same id already exists it is
     * replaced. Registration order determines display order.
     *
     * @param module the module to register.
     * @return {@code this} for chaining.
     */
    public DebugHud register(DebugModule module) {
        modules.put(module.getId(), module);
        return this;
    }

    /**
     * Toggles an individual module by id. Silently ignores unknown ids so
     * keybind handlers don't need null-guards.
     *
     * @param id the module id, e.g. {@code "chunk"}.
     */
    public void toggleModule(String id) {
        DebugModule m = modules.get(id);
        if (m != null) {
            m.toggle();
            LOG.info("[DebugHud] - Toggle - Module '{}' ({}): {}",
                    m.getDisplayName(), id, m.isEnabled() ? "ON" : "OFF");
        }
    }

    /**
     * Enables or disables a module by id.
     *
     * @param id      the module id.
     * @param enabled {@code true} to enable.
     */
    public void setModuleEnabled(String id, boolean enabled) {
        DebugModule m = modules.get(id);
        if (m != null) m.setEnabled(enabled);
    }

    /** @return whether a module is currently enabled, or {@code false} if unknown. */
    public boolean isModuleEnabled(String id) {
        DebugModule m = modules.get(id);
        return m != null && m.isEnabled();
    }

    /** @return an unmodifiable view of all registered modules, in registration order. */
    public Map<String, DebugModule> modules() {
        return Collections.unmodifiableMap(modules);
    }

    // ===============================================================
    // HUD Visibility
    // ===============================================================

    /** Toggles the whole HUD on or off (individual module states are preserved). */
    public void toggleVisible() {
        visible = !visible;
        LOG.info("[DebugHud] - Visibility - HUD is now {}", visible ? "VISIBLE" : "HIDDEN");
    }

    public void setVisible(boolean visible) { this.visible = visible; }

    /** @return whether the HUD is currently visible. */
    public boolean isVisible() { return visible; }

    // ===============================================================
    // Tick / Output
    // ===============================================================

    /**
     * Should be called once per tick/frame. Periodically logs a summary of all
     * enabled modules to the console (useful before a 2-D HUD overlay renderer
     * exists). Log output is rate-limited to {@value LOG_INTERVAL_MS} ms.
     */
    public void tick() {
        if (!visible) return;
        long now = System.currentTimeMillis();
        if (now - lastLogMs < LOG_INTERVAL_MS) return;
        lastLogMs = now;

        List<String> all = lines();
        if (!all.isEmpty()) {
            LOG.info("[DebugHud] ---- Debug Info ----");
            for (String line : all) {
                LOG.info("[DebugHud]  {}", line);
            }
        }
    }

    /**
     * @return all lines from every enabled module, ready for a 2-D HUD overlay.
     *         Returns an empty list when the HUD is hidden or no modules are enabled.
     */
    public List<String> lines() {
        if (!visible) return List.of();
        List<String> result = new ArrayList<>();
        for (DebugModule module : modules.values()) {
            if (!module.isEnabled()) continue;
            List<String> moduleLines = module.lines();
            if (!moduleLines.isEmpty()) {
                result.add("== " + module.getDisplayName());
                result.addAll(moduleLines);
                result.add("");
            }
        }
        return result;
    }

    /**
     * Convenience: returns all enabled-module lines for a specific module id,
     * or an empty list if the module is absent, disabled, or the HUD is hidden.
     *
     * @param id the module id.
     */
    public List<String> linesFor(String id) {
        if (!visible) return List.of();
        DebugModule m = modules.get(id);
        if (m == null) return List.of();
        return m.lines();
    }
}
