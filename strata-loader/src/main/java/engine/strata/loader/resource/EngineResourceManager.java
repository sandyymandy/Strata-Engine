package engine.strata.loader.resource;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;
import engine.strata.api.resource.ResourceManager;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * The engine's concrete {@link ResourceManager} implementation.
 *
 * <p>Maintains an ordered list of {@link AddonPack AddonPacks} (highest
 * priority first). {@link #getAsset(Identifier)} walks the list and returns
 * the first pack that contains the requested asset — no extraction, pure
 * streaming from each pack's underlying source.
 *
 * <p>Override semantics: if Pack A appears before Pack B in the list and
 * both contain {@code assets/strata/textures/stone.png}, Pack A's version
 * is served. This is identical to Minecraft's resource pack priority model.
 *
 * <p>The singleton instance is accessible via {@link #INSTANCE}. It is
 * populated during Phase 2 (Load) by the Base Plugin calling
 * {@link #addPack(AddonPack)} for every addon in priority order.
 */
public final class EngineResourceManager implements ResourceManager {

    private static final Logger LOG = StrataLogger.get(EngineResourceManager.class);

    /** The single shared instance used throughout the engine. */
    public static final EngineResourceManager INSTANCE = new EngineResourceManager();

    private final List<AddonPack> packs = new ArrayList<>();

    private EngineResourceManager() {}

    // ===============================================================
    // Pack Registration
    // ===============================================================

    /**
     * Adds a pack to the <em>end</em> of the priority list (lowest priority
     * among those already added). Typically the Base Plugin adds packs from
     * highest to lowest priority during Phase 2 Load.
     *
     * @param pack the {@link AddonPack} to add.
     */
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
