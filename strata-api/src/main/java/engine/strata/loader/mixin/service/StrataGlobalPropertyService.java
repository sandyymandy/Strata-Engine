package engine.strata.loader.mixin.service;

import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.IPropertyKey;

import java.util.HashMap;
import java.util.Map;

// ===============================================================
// StrataGlobalPropertyService
// ===============================================================

/**
 * The engine's implementation of Mixin's global property service.
 *
 * <p>Mixin stores a handful of cross-cutting properties (its container set, the
 * active transformer handle, environment flags) through an
 * {@link IGlobalPropertyService} it discovers via {@code ServiceLoader}. Outside
 * Minecraft no such service exists, so the engine supplies this map-backed one.
 * Keys are simple string wrappers; values are stored and retrieved untyped, with
 * defaulting and string coercion mirroring the contract the framework expects.
 *
 * <p>This service holds no engine state and must not reference engine types
 * beyond the loader utilities: Mixin instantiates it reflectively very early in
 * bootstrap, before the engine's own systems exist.
 */
public final class StrataGlobalPropertyService implements IGlobalPropertyService {

    private final Map<String, Object> properties = new HashMap<>();

    // ===============================================================
    // Key Resolution
    // ===============================================================

    @Override
    public IPropertyKey resolveKey(String name) {
        return new StringPropertyKey(name);
    }

    // ===============================================================
    // Property Access
    // ===============================================================

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getProperty(IPropertyKey key) {
        return (T) properties.get(keyOf(key));
    }

    @Override
    public void setProperty(IPropertyKey key, Object value) {
        properties.put(keyOf(key), value);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getProperty(IPropertyKey key, T defaultValue) {
        Object value = properties.get(keyOf(key));
        return value != null ? (T) value : defaultValue;
    }

    @Override
    public String getPropertyString(IPropertyKey key, String defaultValue) {
        Object value = properties.get(keyOf(key));
        return value != null ? value.toString() : defaultValue;
    }

    private static String keyOf(IPropertyKey key) {
        return key.toString();
    }

    // ===============================================================
    // Inner Types
    // ===============================================================

    /**
     * A string-backed property key. Equality and hashing are by the wrapped name
     * so the same logical property resolves to the same map entry regardless of
     * key instance.
     */
    private record StringPropertyKey(String name) implements IPropertyKey {

        @Override
        public String toString() {
            return name;
        }
    }
}
