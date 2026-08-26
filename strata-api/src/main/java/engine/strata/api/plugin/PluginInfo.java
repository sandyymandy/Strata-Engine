package engine.strata.api.plugin;

import engine.strata.api.data.DataContainer;
import engine.strata.api.registry.Identifier;
import engine.strata.api.version.Version;

import java.util.List;
import java.util.Map;

/**
 * What one loaded plugin says about itself, as another plugin may read it.
 *
 * <p>A record rather than an interface with a loader-side implementation: this is data,
 * it is immutable, and a second type to keep in step would buy nothing.
 *
 * @param id          the plugin's identifier, unique across a boot.
 * @param name        its display name, defaulting to the id when it declares none.
 * @param version     its declared version, parsed when the descriptor was read.
 * @param description a one-line description, or empty.
 * @param authors     who wrote it, in declaration order; possibly empty.
 * @param license     an SPDX identifier such as {@code MIT}, or empty.
 * @param contact     free-form contact keys such as {@code homepage} or {@code issues}.
 * @param icon        an asset path to its icon, or empty.
 * @param custom      the descriptor's {@code "custom"} block, empty when it declared none.
 * @param builtin     {@code true} for a plugin loaded from the classpath rather than a jar,
 *                    which today means the engine itself.
 */
public record PluginInfo(
        Identifier          id,
        String              name,
        Version             version,
        String              description,
        List<String>        authors,
        String              license,
        Map<String, String> contact,
        String              icon,
        DataContainer       custom,
        boolean             builtin
) {

    /**
     * @param key a contact key such as {@code "homepage"}, {@code "issues"} or
     *            {@code "sources"}.
     * @return the value, or empty if the plugin declared no such key.
     */
    public String contact(String key) {
        return contact.getOrDefault(key, "");
    }
}
