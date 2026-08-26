package engine.strata.client;

import engine.helios.rendering.rendering.loop.FramerateCap;
import engine.strata.api.registry.Identifier;
import engine.strata.common.config.Config;
import engine.strata.common.config.ConfigOption;

// ===============================================================
// ClientConfig
// ===============================================================

/**
 * What the client reads before it opens a window.
 *
 * <p>Every one of these was a {@code static final} nobody could change without a compiler.
 * They are per instance like everything else under {@code configs/}, so two instances can
 * be a machine that draws to the horizon and one that runs on a laptop.
 *
 * <p>Held rather than copied into a record: the framerate cap is changed while the game
 * runs, and a setting a player changes at runtime should still be set next time.
 */
public final class ClientConfig {

    private final Config config = Config.of(Identifier.ofEngine("client"),
            "StrataEngine client settings.");

    private final ConfigOption<Integer> renderDistance = config.declare(ConfigOption.ofInt(
            "render_distance", 256,
            "How far, in chunks, terrain is drawn. The largest single cost there is."));

    private final ConfigOption<String> worldName = config.declare(ConfigOption.ofString(
            "world", "World",
            "The world singleplayer opens, and its folder under saves/."));

    private final ConfigOption<Double> mouseSensitivity = config.declare(ConfigOption.ofDouble(
            "mouse_sensitivity", 0.15,
            "How far the view turns per pixel of mouse movement."));

    private final ConfigOption<Integer> guiScale = config.declare(ConfigOption.ofInt(
            "gui_scale", 0,
            "How large the interface is drawn, as whole multiples. 0 picks one from"
                    + " the window size, which is what most displays want."));

    private final ConfigOption<String> framerateCap = config.declare(ConfigOption.ofString(
            "framerate_cap", FramerateCap.UNCAPPED.name(),
            "One of: " + names() + ".\n"
                    + "Changed in game as well, and remembered here when it is."));

    /**
     * Which model a player is drawn with.
     *
     * <p>A setting rather than a convention because an entity's registry id and
     * its model's file name are not the same question, and tying them together
     * would mean an artist could not try a second model without renaming the
     * first. The default is where a model dropped into an asset pack lands.
     */
    private final ConfigOption<String> playerModel = config.declare(ConfigOption.ofString(
            "player_model", "strata:models/entities/player",
            "The .strentity a player is drawn with, resolved under assets/."));

    public ClientConfig() {
        config.load();
    }

    // ===============================================================
    // Settings
    // ===============================================================

    public int renderDistance() {
        return Math.max(1, config.get(renderDistance));
    }

    /** @return the scale the player asked for, or {@code 0} for automatic. */
    public int guiScale() {
        return config.get(guiScale);
    }

    /**
     * @return the identifier of the model a player is drawn with.
     */
    public Identifier playerModel() {
        return Identifier.of(config.get(playerModel));
    }

    public String worldName() {
        return config.get(worldName);
    }

    public float mouseSensitivity() {
        return (float) Math.max(0.001, config.get(mouseSensitivity));
    }

    /** @return the saved cap, or uncapped if the file names one this build does not have. */
    public FramerateCap framerateCap() {
        String name = config.get(framerateCap);
        for (FramerateCap cap : FramerateCap.values()) {
            if (cap.name().equalsIgnoreCase(name)) {
                return cap;
            }
        }
        return FramerateCap.UNCAPPED;
    }

    /** Remembers a cap the player chose while playing. */
    public void setFramerateCap(FramerateCap cap) {
        config.set(framerateCap, cap.name());
        config.save();
    }

    private static String names() {
        StringBuilder all = new StringBuilder();
        for (FramerateCap cap : FramerateCap.values()) {
            if (all.length() > 0) {
                all.append(", ");
            }
            all.append(cap.name());
        }
        return all.toString();
    }
}
