package engine.strata.client.render.entity.anim;

import engine.strata.api.registry.Identifier;
import engine.strata.client.render.RenderUtils;
import engine.strata.client.render.entity.format.EntityModelFormatException;
import engine.strata.client.render.entity.format.RawAnimation;
import engine.strata.client.render.entity.format.RawAnimation.RawClip;
import engine.strata.client.render.entity.format.StrAnimReader;
import engine.strata.client.render.entity.model.Skeleton;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

// ===============================================================
// ClipLibrary
// ===============================================================

/**
 * Finds a model's clips on disk, checks they belong to it, and bakes them.
 *
 * <p>A model identifier names its clips the way it names its skin, by exchanging
 * one path segment:
 *
 * <pre>
 *   strata:models/entities/player  &rarr;  strata:animations/entities/player.stranim
 * </pre>
 *
 * <p>A convention rather than a reference stored in either file, for the reason
 * {@code .strentity} stopped naming its own skin: a model welded to the name of a
 * sibling file cannot be renamed, and cannot be given a second set of anything.
 *
 * <p>Results are cached by model identifier. Three hundred players share one
 * model, one skeleton and one set of clips; baking them per entity would be three
 * hundred copies of the same arrays.
 */
public final class ClipLibrary {

    private static final Logger LOG = CoreLogger.get(ClipLibrary.class);

    /** Where models live, and where their clips live, under an asset namespace. */
    private static final String MODEL_PREFIX = "models/";
    private static final String ANIMATION_PREFIX = "animations/";

    private final Map<Identifier, Map<String, AnimationClip>> cache = new HashMap<>();

    /**
     * Identifiers already attempted and failed, so a broken clip file produces one
     * log line rather than one per frame per entity.
     */
    private final Map<Identifier, Boolean> failed = new HashMap<>();

    // ===============================================================
    // Loading
    // ===============================================================

    /**
     * Loads every clip authored for a model, or returns the ones already loaded.
     *
     * <p>A model with no clip file is not an error and is not retried: a crate has
     * no animations and should not be treated as broken for it.
     *
     * @param modelId  the model's identifier, without a file extension.
     * @param skeleton the model's skeleton, which channels resolve against.
     * @return the clips by name, possibly empty. Never {@code null}.
     */
    public Map<String, AnimationClip> load(Identifier modelId, Skeleton skeleton) {
        Map<String, AnimationClip> cached = cache.get(modelId);
        if (cached != null) {
            return cached;
        }
        if (failed.containsKey(modelId)) {
            return Map.of();
        }

        Identifier file = Identifier.of(
                animationsFor(modelId).getNamespace(),
                animationsFor(modelId).getPath() + ".stranim");

        Map<String, AnimationClip> clips;
        try {
            clips = read(file, skeleton);
        } catch (RuntimeException e) {
            /*
             * One line, once. A clip file that will not load leaves the model drawing at
             * its bind pose, which is a far better outcome than failing the client over
             * an asset - and retrying every frame would bury the line that says why.
             */
            failed.put(modelId, Boolean.TRUE);
            LOG.error("Animations for {} could not be loaded; it will not animate", modelId, e);
            return Map.of();
        }

        cache.put(modelId, clips);
        return clips;
    }

    /**
     * Loads one clip by name.
     *
     * @param modelId  the model's identifier.
     * @param skeleton the model's skeleton.
     * @param name     the clip's authored name.
     * @return the clip, or {@code null} when the model has no clip by that name.
     */
    public AnimationClip clip(Identifier modelId, Skeleton skeleton, String name) {
        return load(modelId, skeleton).get(name);
    }

    private Map<String, AnimationClip> read(Identifier file, Skeleton skeleton) {
        RawAnimation raw;
        try (InputStream stream = RenderUtils.openAsset(file)) {
            if (stream == null) {
                LOG.debug("No clip file at {}; the model will not animate", file);
                return Map.of();
            }
            raw = StrAnimReader.read(stream, file.toString());
        } catch (EntityModelFormatException e) {
            throw e;
        } catch (Exception e) {
            throw new EntityModelFormatException("\"" + file + "\" could not be opened", e);
        }

        checkBinding(raw, skeleton, file.toString());

        Map<String, AnimationClip> clips = new LinkedHashMap<>(raw.clips().size() * 2);
        for (RawClip clip : raw.clips()) {
            AnimationClip baked = AnimationClip.bake(clip, skeleton, file.toString());
            AnimationClip existing = clips.putIfAbsent(baked.name(), baked);
            if (existing != null) {
                LOG.warn("Clip file {} holds two clips named '{}'; the second is ignored",
                        file, baked.name());
            }
        }

        LOG.info("Loaded {} clip(s) from {}: {}",
                clips.size(), file, String.join(", ", clips.keySet()));
        return Map.copyOf(clips);
    }

    // ===============================================================
    // Binding
    // ===============================================================

    /**
     * Reports clips authored against a different skeleton, and plays them anyway.
     *
     * <p>The fingerprint is a hash over the ordered bone names, so it moves the
     * moment a bone is added, removed or renamed &mdash; which is exactly when
     * somebody most wants their existing clips, to keep working while the rig
     * changes under them. Adding one bone to a forty-bone rig invalidated every
     * clip authored against it, and a rig gains bones constantly.
     *
     * <p><b>Nothing below this needs the guarantee.</b> Binding resolves each
     * channel's target by name: {@link AnimationClip#bake} drops a channel naming a
     * bone the model does not have, says which ones, and says so again when a clip
     * binds to nothing at all. A partially-matching rig therefore degrades to the
     * bones it does share rather than to nonsense, and the two warnings say which
     * bones were lost.
     *
     * <p>The risk this used to prevent is real but smaller than the cost: two
     * unrelated models sharing a bone name animate each other's geometry, and it
     * reads as "the animation is bad" rather than as a binding fault. That is what
     * the warning is for, and it names both fingerprints because the only useful
     * next question is which file is the stale one. The toolkit already takes this
     * position on import &mdash; it warns and imports the clips regardless.
     *
     * <p>Public because it is the one step of loading worth asserting on directly.
     *
     * @param raw      the parsed clips.
     * @param skeleton the skeleton they are being bound to.
     * @param source   the clip file, quoted in the message.
     * @return {@code true} when the two were authored together.
     */
    public static boolean checkBinding(RawAnimation raw, Skeleton skeleton, String source) {
        int expected = skeleton.fingerprint();
        if (raw.skeletonFingerprint() == expected) {
            return true;
        }
        LOG.warn("\"{}\" was authored against a skeleton with fingerprint {}, but the model"
                + " it is bound to has {} ({} bones). Channels naming a bone this rig does"
                + " not have are listed below and dropped; the rest play. Re-export"
                + " whichever file is older to silence this.",
                source,
                StrAnimReader.fingerprintText(raw.skeletonFingerprint()),
                StrAnimReader.fingerprintText(expected),
                skeleton.size());
        return false;
    }

    /**
     * The clip identifier a model uses by default: the same path with
     * {@code models/} exchanged for {@code animations/}.
     *
     * @param modelId the model's identifier.
     * @return the clip file's identifier, without a file extension.
     */
    public static Identifier animationsFor(Identifier modelId) {
        String path = modelId.getPath();
        String animations = path.startsWith(MODEL_PREFIX)
                ? ANIMATION_PREFIX + path.substring(MODEL_PREFIX.length())
                : ANIMATION_PREFIX + path;
        return Identifier.of(modelId.getNamespace(), animations);
    }
}
