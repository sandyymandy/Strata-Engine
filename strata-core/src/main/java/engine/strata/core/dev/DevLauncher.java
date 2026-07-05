package engine.strata.core.dev;

import engine.helios.backend.GraphicsApi;
import engine.helios.rendering.RenderEngineConfig;
import engine.strata.core.input.InputSystem;
import engine.helios.util.HeliosLog;
import engine.strata.api.resource.AddonPackFactory;
import engine.strata.api.resource.ResourceManager;
import engine.strata.api.resource.ResourceProvider;
import engine.strata.core.StrataEngine;
import engine.strata.core.resource.CoreResourceBootstrap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

// ===============================================================
// DevLauncher
// ===============================================================

/**
 * Developer-environment entry point for running the engine directly from an IDE
 * or Gradle, without the full Loader boot sequence.
 *
 * <p>The production path launches through {@code strata-loader} with a
 * {@code --gameInstance <path>} flag and mounts addon packs during Phase 2. For
 * day-to-day rendering work that ceremony is unnecessary, so this harness stands
 * the engine up directly: it installs Core's resource system, optionally mounts
 * a single developer addon folder passed on the command line, boots
 * {@link StrataEngine}, and runs the {@link SpinningTriangleDemo}.
 *
 * <p>Usage:
 * <pre>
 *   DevLauncher [--addon &lt;folder&gt;] [--width &lt;px&gt;] [--height &lt;px&gt;] [--no-vsync]
 * </pre>
 *
 * <p>All paths are resolved through the NIO {@link Path} API; nothing is
 * hardcoded with platform separators. When {@code --addon} points at a folder
 * containing a {@code shaders/} tree, that folder becomes the active shader pack
 * under the pack-level override rule, letting a developer iterate on shaders by
 * editing files in place &mdash; they are streamed, never extracted.
 */
public final class DevLauncher {

    private static final HeliosLog LOG = HeliosLog.of("DevLauncher");

    private DevLauncher() {
    }

    // ===============================================================
    // Entry Point
    // ===============================================================

    /**
     * Boots the engine in developer mode and runs the demo game.
     *
     * @param args optional {@code --addon/--width/--height/--no-vsync} flags.
     */
    public static void main(String[] args) {
        Args parsed = Args.parse(args);

        /*
         * The developer working directory acts as the "instance root" here. All
         * engine paths (shader cache, optional addon) are resolved relative to
         * it via NIO, mirroring how the Loader would bind an instance context.
         */
        Path workingRoot = Paths.get("").toAbsolutePath();
        Path shaderCacheDir = workingRoot.resolve(".strata-dev").resolve("shader-cache");

        LOG.status("Boot", "Developer launch from {} ({}x{}, vsync={})",
                workingRoot, parsed.width, parsed.height, parsed.vsync);

        /*
         * Install Core's resource system first so a developer addon can be
         * mounted before the engine resolves any shader. The engine's own
         * built-in shaders live on the classpath and are always available as a
         * fallback even when no addon is mounted.
         */
        CoreResourceBootstrap.install();
        if (parsed.addonFolder != null) {
            mountDevAddon(parsed.addonFolder);
        }

        RenderEngineConfig config = new RenderEngineConfig(
                GraphicsApi.GLFW_VULKAN,
                "StrataEngine Dev",
                parsed.width,
                parsed.height,
                "StrataEngine — Dev Launcher",
                parsed.vsync,
                true,
                2);

        StrataEngine engine = StrataEngine.boot(
                config, shaderCacheDir, StrataEngine.DEFAULT_TICKS_PER_SECOND);

        /*
         * The input system attaches GLFW callbacks to the live window, so it is
         * created after the engine (and its window) exist but before the loop
         * starts. The voxel demo drives its fly camera from this input.
         */
        InputSystem input = new InputSystem(engine.renderEngine().windowHandle());
        engine.run(new VoxelWorldDemo(input, 20260704L));

        LOG.status("Exit", "Developer session ended cleanly");
    }

    // ===============================================================
    // Developer Addon Mounting
    // ===============================================================

    /**
     * Mounts a single developer addon folder as the highest-priority pack so its
     * {@code shaders/} and {@code assets/} override the built-ins during
     * iteration.
     *
     * @param addonFolder the developer addon folder path.
     */
    private static void mountDevAddon(Path addonFolder) {
        if (!Files.isDirectory(addonFolder)) {
            throw new IllegalArgumentException(
                    "[DevLauncher] - Error - --addon path is not a folder: " + addonFolder);
        }
        try {
            ResourceManager resources = ResourceProvider.resourceManager();
            AddonPackFactory factory = ResourceProvider.addonPackFactory();
            resources.addPackFirst(factory.fromFolder(addonFolder));
            LOG.status("Mount", "Mounted developer addon folder '{}' at highest priority",
                    addonFolder.getFileName());
        } catch (IOException e) {
            throw new IllegalStateException(
                    "[DevLauncher] - Error - Failed to mount developer addon " + addonFolder, e);
        }
    }

    // ===============================================================
    // Argument Parsing
    // ===============================================================

    /**
     * Parsed developer launch arguments with sensible defaults.
     */
    private static final class Args {
        private Path addonFolder = null;
        private int width = 1280;
        private int height = 720;
        private boolean vsync = true;

        static Args parse(String[] args) {
            Args a = new Args();
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--addon" -> a.addonFolder = Paths.get(requireValue(args, ++i, "--addon"));
                    case "--width" -> a.width = Integer.parseInt(requireValue(args, ++i, "--width"));
                    case "--height" -> a.height = Integer.parseInt(requireValue(args, ++i, "--height"));
                    case "--no-vsync" -> a.vsync = false;
                    default -> throw new IllegalArgumentException(
                            "[DevLauncher] - Error - Unrecognized argument: " + args[i]);
                }
            }
            return a;
        }

        private static String requireValue(String[] args, int index, String flag) {
            if (index >= args.length) {
                throw new IllegalArgumentException(
                        "[DevLauncher] - Error - Missing value for " + flag);
            }
            return args[index];
        }
    }
}
