package engine.strata.common.resource;

import engine.strata.api.registry.Identifier;
import engine.strata.api.resource.AddonPack;
import engine.strata.common.util.CoreLogger;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

// ===============================================================
// ClasspathAddonPack
// ===============================================================

/**
 * The engine's own assets, as a pack like any other.
 *
 * <p>They were reachable before &mdash; every loader kept a classloader fallback for
 * exactly this &mdash; but they were not <em>listable</em>, because a classloader answers
 * "give me this path" and never "what do you have". Three loaders each had their own copy
 * of the fallback and none of them could enumerate anything, so the engine could load its
 * own material file by name and could not say which material files it shipped.
 *
 * <p>Making them a pack fixes both: the resource system serves them through the same
 * interface as an addon's, and a listing walks the code source this class was loaded from
 * &mdash; a directory in a development checkout, a jar in a packaged one.
 *
 * <p>It is consulted <em>last</em>, after every mounted pack, so an addon still overrides
 * a shipped asset exactly as before.
 */
public final class ClasspathAddonPack implements AddonPack {

    private static final Logger LOG = CoreLogger.get(ClasspathAddonPack.class);

    private static final String ASSETS = "assets";

    private final ClassLoader loader = ClasspathAddonPack.class.getClassLoader();

    @Override
    public String name() {
        return "engine (classpath)";
    }

    // ===============================================================
    // Reading
    // ===============================================================

    @Override
    public boolean contains(Identifier id) {
        return containsResource(ASSETS, id);
    }

    @Override
    public Optional<InputStream> open(Identifier id) {
        return openResource(ASSETS, id);
    }

    @Override
    public boolean containsResource(String base, Identifier id) {
        return resource(base, id) != null;
    }

    @Override
    public Optional<InputStream> openResource(String base, Identifier id) {
        URL url = resource(base, id);
        if (url == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(url.openStream());
        } catch (IOException unreadable) {
            LOG.warn("{} is on the classpath but could not be opened", id, unreadable);
            return Optional.empty();
        }
    }

    @Override
    public boolean hasResourcesUnder(String base) {
        return loader.getResource(base) != null;
    }

    private URL resource(String base, Identifier id) {
        URL fromContext = Thread.currentThread().getContextClassLoader()
                .getResource(id.getResourcePath(base));
        return fromContext != null ? fromContext : loader.getResource(id.getResourcePath(base));
    }

    // ===============================================================
    // Listing
    // ===============================================================

    /**
     * Asks the classloader where the assets are, and walks each answer.
     *
     * <p>The code source of this class is the wrong thing to walk, which is not obvious
     * until it bites: a Gradle build puts classes in {@code build/classes/java/main} and
     * resources in {@code build/resources/main}, so walking the directory this class came
     * from finds no assets at all in a development checkout, and every asset in a
     * packaged jar where the two are merged. Asking for the {@code assets} directory
     * itself works in both.
     *
     * <p>More than one classpath entry may answer, and all of them are listed: whatever
     * shipped alongside the engine is the engine's as far as this pack is concerned.
     */
    @Override
    public Set<Identifier> listAssets() throws IOException {
        Set<Identifier> found = new HashSet<>();
        Enumeration<URL> roots = loader.getResources(ASSETS);

        while (roots.hasMoreElements()) {
            URL root = roots.nextElement();
            try {
                if ("jar".equals(root.getProtocol())) {
                    listJar(root, found);
                } else {
                    listDirectory(Path.of(root.toURI()), found);
                }
            } catch (URISyntaxException | RuntimeException notWalkable) {
                LOG.warn("The assets at {} could not be listed", root, notWalkable);
            }
        }
        return Collections.unmodifiableSet(found);
    }

    private static void listDirectory(Path assets, Set<Identifier> into) throws IOException {
        if (!Files.isDirectory(assets)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(assets)) {
            walk.filter(Files::isRegularFile).forEach(file ->
                    add(into, assets.relativize(file).toString().replace('\\', '/')));
        }
    }

    /**
     * A {@code jar:file:/...jar!/assets} URL names the archive before the {@code !}; the
     * entries inside it are what there is to walk.
     */
    private static void listJar(URL root, Set<Identifier> into) throws IOException, URISyntaxException {
        String form = root.toString();
        String archive = form.substring("jar:".length(), form.lastIndexOf("!/"));

        try (JarFile jar = new JarFile(Path.of(URI.create(archive)).toFile())) {
            for (JarEntry entry : Collections.list(jar.entries())) {
                if (entry.isDirectory() || !entry.getName().startsWith(ASSETS + "/")) {
                    continue;
                }
                add(into, entry.getName().substring(ASSETS.length() + 1));
            }
        }
    }

    /**
     * Turns {@code strata/materials/blocks/stone.strmat} into an identifier, and skips
     * anything that is not shaped like one &mdash; a stray file at the assets root, or a
     * directory named something an identifier cannot say.
     */
    private static void add(Set<Identifier> into, String relative) {
        int slash = relative.indexOf('/');
        if (slash < 1 || slash == relative.length() - 1) {
            return;
        }
        String namespace = relative.substring(0, slash);
        String path      = relative.substring(slash + 1);
        if (Identifier.isNamespaceValid(namespace) && Identifier.isPathValid(path)) {
            into.add(Identifier.of(namespace, path));
        }
    }

    @Override
    public void close() {
        /* Nothing is held open; every read opens and closes its own stream. */
    }
}
