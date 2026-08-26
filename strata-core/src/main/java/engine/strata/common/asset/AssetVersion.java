package engine.strata.common.asset;

import engine.strata.api.registry.Identifier;
import engine.strata.api.version.FormatVersion;
import engine.strata.api.version.FormatVersion.Scope;

// ===============================================================
// AssetVersion
// ===============================================================

/**
 * The authored formats the engine reads, and how far back each can be read.
 *
 * <p>The counterpart to {@code SaveVersion}, and separate from it for one reason:
 * these files live in the game archive rather than in a save. They are never
 * written by the engine, they are never recorded in a world's
 * {@link engine.strata.api.version.VersionManifest}, and a version the engine
 * cannot read is a reason to skip one asset and say so &mdash; not a reason to
 * refuse to open a world that does not contain it. {@link Scope#ASSET} is what
 * carries that distinction, and it is also what makes a failure message say
 * "re-export it" rather than "save it forward", which is advice you cannot follow
 * for a model.
 *
 * <p>Declaring them here is what gives "which formats does this build read, and how
 * far back" an answer. Before this they were four private constants named
 * {@code MAX_SUPPORTED_VERSION} in four unrelated readers, none of which had a lower
 * bound at all &mdash; so a file from before a format had a string table passed the
 * check and failed later, deep in a parse, with a message about running out of bytes.
 *
 * <h2>Loading, and why it is forced</h2>
 *
 * <p>A constant only registers when its class is initialised, and a class is only
 * initialised when something touches it. Every reader touches this one, so the
 * formats are registered by the time anything has been read &mdash; but a diagnostic
 * that listed formats before any asset had loaded would see an empty table, which is
 * why {@link #touch()} exists and why boot calls it.
 */
public final class AssetVersion {

    /**
     * {@code .strentity} &mdash; entity geometry, its two bone hierarchies and its
     * skinning.
     *
     * <p>200: the original. 300: armatures. 301: an armature gains a parent bone.
     * 400: a skin reference. 500: that reference removed again. 510: texture records
     * gain the UV grid size.
     *
     * <p>Reads back to 200 because every published version is still in the wild and
     * the header is a handful of conditionals rather than five parsers. It is a
     * binary format whose version doubles as a marketing number, which is why these
     * jump in hundreds where every other format here counts by one.
     */
    public static final FormatVersion ENTITY_MODEL = FormatVersion.register(
            Identifier.ofEngine("entity_model"), ".strentity", 511, 200, Scope.ASSET);

    /**
     * {@code .strskin} &mdash; the texture and material set a model wears.
     *
     * <p>JSON, and read identically at every revision so far, which is why the floor
     * is 1: nothing about an older skin is unreadable, so refusing one would be
     * refusing a file this build understands perfectly.
     */
    public static final FormatVersion ENTITY_SKIN = FormatVersion.register(
            Identifier.ofEngine("entity_skin"), ".strskin", 3, 1, Scope.ASSET);

    /**
     * {@code .stranim} &mdash; animation clips.
     *
     * <p>1: four interpolation modes, per-keyframe interpolation, optional bezier
     * handles, an optional second value per keyframe, and a reserved event section.
     *
     * <ul>
     *   <li><b>1</b> &mdash; clips, channels, keyframes, four interpolation modes.</li>
     *   <li><b>2</b> &mdash; a keyframe could carry an easing, behind a key flag.</li>
     *   <li><b>3</b> &mdash; easing removed. Its two flag bits are no longer read, and a
     *       version 2 file that set them has those bytes skipped rather than parsed.
     *       Nothing ever wrote them &mdash; Blockbench has no per-keyframe easing to
     *       export &mdash; so every clip written under version 2 is byte-for-byte what
     *       version 1 wrote, and all of them still load.</li>
     * </ul>
     *
     * <p>Its own line rather than a bump of {@link #ENTITY_MODEL}: geometry and
     * animation change for unrelated reasons, and re-exporting a model to fix a UV
     * has no business invalidating the clips authored against it. What couples the
     * two is the skeleton fingerprint, which couples them by shape.
     */
    public static final FormatVersion ENTITY_ANIMATION = FormatVersion.register(
            Identifier.ofEngine("entity_animation"), ".stranim", 3, 1, Scope.ASSET);

    /**
     * {@code .stranimgraph} &mdash; the animation state machine.
     *
     * <p>1: parameters, layers with bone masks, states, transitions and blend spaces.
     *
     * <p>The one asset format both sides load. It names clips and bones by string and
     * holds nothing a headless server cannot use, which is what lets the same file be
     * evaluated identically on the client and the server.
     */
    public static final FormatVersion ANIMATION_GRAPH = FormatVersion.register(
            Identifier.ofEngine("animation_graph"), ".stranimgraph", 1, 1, Scope.ASSET);

    /**
     * {@code .strprop} &mdash; block and item models, authored by the same toolkit.
     *
     * <p>1: the original. 2: material variables became full PBR entries rather than
     * plain texture strings.
     *
     * <p>Carried in the file as {@code strata_format_version} and, until asset
     * formats were declared, read by nobody: the exporter stamped a number the engine
     * never looked at, so a prop from a newer toolkit would have been parsed as though
     * it were current and quietly lost whatever it had gained.
     *
     * <p>A file with no such field is treated as current, because every block model
     * shipped with the engine predates the field and all of them are readable. That
     * is the same allowance {@link #ENTITY_SKIN} makes and for the same reason.
     */
    public static final FormatVersion PROP_MODEL = FormatVersion.register(
            Identifier.ofEngine("prop_model"), ".strprop", 2, 1, Scope.ASSET);

    /**
     * {@code .strmat} &mdash; the PBR material set a block or prop wears.
     *
     * <p>1: named materials, each a full PBR entry.
     *
     * <p>Was the one authored format with no version at all. The exporter wrote none, so
     * there was nothing to check, and declaring a number neither side read would have been
     * worse than saying nothing &mdash; it would have looked like a guarantee. The exporter
     * stamps one now, and a file without the field is treated as current, because every
     * {@code .strmat} shipped with the engine predates it. That is the allowance
     * {@link #ENTITY_SKIN} and {@link #PROP_MODEL} already make.
     *
     * <p>Separate from {@link #ENTITY_SKIN} although the same export path writes both and
     * they share the material record shape: one describes a block's faces and the other an
     * entity's texture set, and a change to either has no business invalidating the other.
     */
    public static final FormatVersion BLOCK_MATERIAL = FormatVersion.register(
            Identifier.ofEngine("block_material"), ".strmat", 1, 1, Scope.ASSET);

    private AssetVersion() {
    }

    /**
     * Forces this class to load, and with it every registration above.
     *
     * <p>Called at boot so that a diagnostic listing formats sees all of them rather
     * than only the ones something has happened to read. {@code Packets} does the
     * same thing for the packet table and for the same reason.
     */
    public static void touch() {
        /* Referencing a field is what triggers initialisation; the value is not used. */
        if (ENTITY_MODEL.current() < 1) {
            throw new IllegalStateException(
                    "asset formats failed to register");
        }
    }
}
