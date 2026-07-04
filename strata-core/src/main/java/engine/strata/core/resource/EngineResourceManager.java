package engine.strata.core.resource;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;
import engine.strata.api.resource.ResourceManager;
import engine.strata.core.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * The engine's concrete {@link ResourceManager} implementation, owned by
 * {@code strata-core}.
 *
 * <p>Maintains an ordered list of {@link AddonPack AddonPacks} (highest
 * priority first). {@link #getAsset(Identifier)} and
 * {@link #getResource(String, Identifier)} walk the list and return the first
 * pack that contains the requested resource &mdash; no extraction, pure
 * streaming from each pack's underlying source.
 *
 * <p>Override semantics: if Pack A appears before Pack B in the list and both
 * contain a resource, Pack A's version is served. This mirrors Minecraft's
 * resource-pack priority model.
 *
 * <p>This heavyweight streaming manager lives in Core (alongside the rendering
 * and asset systems that consume it) rather than the Loader. The Loader, which
 * only needs a lightweight bootstrap reader, obtains this manager through the
 * API-level {@link engine.strata.api.resource.ResourceProvider} and mounts packs
 * into it via the {@link ResourceManager} interface. The shared instance is
 * created once and exposed via {@link #instance()}; Core installs it into
 * {@code ResourceProvider} during its initialization.
 */
public final class EngineResourceManager implements ResourceManager {

    private static final Logger LOG = CoreLogger.get(EngineResourceManager.class);

    /** The single shared instance used throughout the engine. */
    private static final EngineResourceManager INSTANCE = new EngineResourceManager();

    private final List<AddonPack> packs = new ArrayList<>();

    private EngineResourceManager() {}

    /**
     * Returns the shared engine resource manager instance.
     *
     * @return the shared {@link EngineResourceManager}.
     */
    public static EngineResourceManager instance() {
        return INSTANCE;
    }

    // ===============================================================
    // Pack Registration
    // ===============================================================

    /**
     * Adds a pack to the <em>end</em> of the priority list (lowest priority
     * among those already added). Typically packs are added from highest to
     * lowest priority during Phase 2 Load.
     *
     * @param pack the {@link AddonPack} to add.
     */
    @Override
    public synchronized void addPack(AddonPack pack) {
        packs.add(pack);
        LOG.info("[ResourceManager] - Mounted - Pack '{}' (priority position {}).",
            pack.name(), packs.size());
    }

    /**
     * Inserts a pack at the front of the priority list (highest priority).
     * Used to prepend a pack that should override everything already loaded.
     *
     * @param pack the {@link AddonPack} to prepend.
     */
    @Override
    public synchronized void addPackFirst(AddonPack pack) {
        packs.add(0, pack);
        LOG.info("[ResourceManager] - Mounted - Pack '{}' at highest priority (position 1).",
            pack.name());
    }

    // ===============================================================
    // ResourceManager Contract
    // ===============================================================

    @Override
    public Optional<InputStream> getAsset(Identifier id) throws IOException {
        for (AddonPack pack : packs) {
            if (pack.contains(id)) {
                return pack.open(id);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean hasAsset(Identifier id) {
        for (AddonPack pack : packs) {
            if (pack.contains(id)) return true;
        }
        return false;
    }

    @Override
    public Optional<InputStream> getResource(String base, Identifier id) throws IOException {
        for (AddonPack pack : packs) {
            if (pack.containsResource(base, id)) {
                return pack.openResource(base, id);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean hasResource(String base, Identifier id) {
        for (AddonPack pack : packs) {
            if (pack.containsResource(base, id)) return true;
        }
        return false;
    }

    @Override
    public Optional<String> getSourcePackName(Identifier id) {
        for (AddonPack pack : packs) {
            if (pack.contains(id)) return Optional.of(pack.name());
        }
        return Optional.empty();
    }

    @Override
    public List<AddonPack> packs() {
        return Collections.unmodifiableList(packs);
    }

    @Override
    public synchronized void unloadAll() throws IOException {
        LOG.info("[ResourceManager] - Unloading - Closing {} pack(s).", packs.size());
        for (AddonPack pack : packs) {
            try {
                pack.close();
            } catch (IOException e) {
                LOG.warn("[ResourceManager] - Warning - Failed to close pack '{}': {}",
                    pack.name(), e.getMessage());
            }
        }
        packs.clear();
        LOG.info("[ResourceManager] - Unloaded - All packs closed and cleared.");
    }
}
