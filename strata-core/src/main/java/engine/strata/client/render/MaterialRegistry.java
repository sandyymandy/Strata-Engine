package engine.strata.client.render;

import engine.strata.api.registry.Identifier;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.world.block.FaceMaterial;
import engine.helios.rendering.rendering.HeliosRenderEngine;
import org.apache.logging.log4j.Logger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// MaterialRegistry
// ===============================================================

/**
 * Assigns each distinct {@link FaceMaterial} a stable integer index and bakes
 * the set into the renderer's GPU material buffer.
 *
 * <p>The mesher writes a material index per face into its vertices; the geometry
 * shader uses that index to fetch a packed material record from the storage
 * buffer and sample the bindless textures it names. This registry is the bridge:
 * it deduplicates materials by object identity (materials are shared constants,
 * so identity is the intended equality), hands out indices in registration
 * order, and at {@link #bake(HeliosRenderEngine)} resolves every texture channel
 * to a bindless slot and packs the records to match the shader's {@code Material}
 * struct.
 *
 * <p>Record layout (std430, 48 bytes, declaration order): albedo slot, metallic
 * {slot,value}, roughness {slot,value}, normal slot, height {slot,pad}, emissive
 * {slot,value}, two pad words. A {@code -1} slot means "use the constant" (or, for
 * the texture-only normal and height slots, "no map"). Height keeps the pair of
 * words ambient occlusion used to occupy so every later field stays at its
 * existing offset; the second word is unused because height has no constant form.
 */
public final class MaterialRegistry {

    private static final Logger LOG = CoreLogger.get(MaterialRegistry.class);

    /** Bytes per packed material record; must match {@code MaterialTable}. */
    private static final int RECORD_BYTES = 48;

    private final Map<FaceMaterial, Integer> indexByMaterial = new IdentityHashMap<>();
    private final List<FaceMaterial> materials = new ArrayList<>();

    // ===============================================================
    // Registration
    // ===============================================================

    /**
     * Returns the index of a material, registering it on first sight.
     *
     * @param material the face material (a shared constant).
     * @return its stable material index.
     */
    public int register(FaceMaterial material) {
        Integer existing = indexByMaterial.get(material);
        if (existing != null) {
            return existing;
        }
        int index = materials.size();
        indexByMaterial.put(material, index);
        materials.add(material);
        return index;
    }

    /**
     * Returns the index of an already-registered material.
     *
     * @param material the face material.
     * @return its index, or {@code 0} if it was never registered (defensive).
     */
    public int indexOf(FaceMaterial material) {
        return indexByMaterial.getOrDefault(material, 0);
    }

    /** @return the number of registered materials. */
    public int size() {
        return materials.size();
    }

    // ===============================================================
    // Bake
    // ===============================================================

    /**
     * Resolves every material's textures to bindless slots and uploads the packed
     * records to the renderer. Call once after all materials are registered, on
     * the render thread.
     *
     * @param engine the render engine, for texture resolution and upload.
     */
    public void bake(HeliosRenderEngine engine) {
        int count = materials.size();
        ByteBuffer packed = ByteBuffer
                .allocateDirect(count * RECORD_BYTES)
                .order(ByteOrder.nativeOrder());

        for (FaceMaterial material : materials) {
            int albedoSlot = engine.resolveTexture(material.albedo());
            packChannelInt(packed, albedoSlot);
            packChannel(packed, engine, material.metallic());
            packChannel(packed, engine, material.roughness());
            packNormal(packed, engine, material.normal());
            packTexture(packed, engine, material.height());
            packChannel(packed, engine, material.emissive());
            packed.putFloat(0.0f).putFloat(0.0f); // pad0, pad1
        }
        packed.flip();

        engine.uploadMaterials(packed, count);
        LOG.info("Baked {} materials into the bindless material buffer", count);
    }

    /**
     * Packs a texture-or-constant channel as an {@code int} slot ({@code -1} when
     * constant) followed by the {@code float} constant value.
     */
    private void packChannel(ByteBuffer buffer, HeliosRenderEngine engine, FaceMaterial.Channel channel) {
        if (channel.isTexture()) {
            buffer.putInt(engine.resolveTexture(channel.textureId()));
            buffer.putFloat(0.0f);
        } else {
            buffer.putInt(-1);
            buffer.putFloat(channel.value());
        }
    }

    /**
     * Packs the normal channel as a single slot ({@code -1} when the geometric
     * normal should be used); the normal has no scalar constant.
     */
    private void packNormal(ByteBuffer buffer, HeliosRenderEngine engine, FaceMaterial.Channel channel) {
        buffer.putInt(channel.isTexture() ? engine.resolveTexture(channel.textureId()) : -1);
    }

    private void packChannelInt(ByteBuffer buffer, int slot) {
        buffer.putInt(slot);
    }

    /**
     * Packs a texture-only channel as a slot ({@code -1} when absent) followed by
     * an unused word, so the record keeps the two-word stride the scalar channels
     * use and later fields stay at their existing offsets.
     */
    private void packTexture(ByteBuffer buffer, HeliosRenderEngine engine, Identifier texture) {
        buffer.putInt(texture != null ? engine.resolveTexture(texture) : -1);
        buffer.putFloat(0.0f);
    }
}
