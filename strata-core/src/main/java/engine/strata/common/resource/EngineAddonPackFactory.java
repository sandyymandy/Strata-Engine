package engine.strata.common.resource;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;
import engine.strata.api.resource.AddonPackFactory;

import java.io.IOException;
import java.nio.file.Path;

// ===============================================================
// EngineAddonPackFactory
// ===============================================================

/**
 * Core's concrete {@link AddonPackFactory}, building the heavyweight streaming
 * {@link AddonPack} implementations that live in this module.
 *
 * <p>The Loader discovers addon sources during boot but is decoupled from Core
 * at compile time, so it never names {@link ZipAddonPack}, {@link FolderAddonPack},
 * or {@link JarAddonPack} directly. Instead it obtains this factory through
 * {@link engine.strata.api.resource.ResourceProvider} and calls the appropriate
 * {@code from*} method for each source it finds. Every pack produced streams in
 * place; nothing is extracted to disk.
 */
public final class EngineAddonPackFactory implements AddonPackFactory {

    @Override
    public AddonPack fromZip(Path zipPath) throws IOException {
        return new ZipAddonPack(zipPath);
    }

    @Override
    public AddonPack fromFolder(Path folderPath) throws IOException {
        return new FolderAddonPack(folderPath);
    }

    @Override
    public AddonPack fromJar(Path jarPath, Identifier addonId, String sourceName) throws IOException {
        return new JarAddonPack(jarPath, addonId, sourceName);
    }
}
