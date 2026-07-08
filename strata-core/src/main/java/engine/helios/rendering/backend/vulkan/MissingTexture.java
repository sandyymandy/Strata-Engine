package engine.helios.rendering.backend.vulkan;

import engine.helios.rendering.util.RenderInitException;
import org.lwjgl.stb.STBImageWrite;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static org.lwjgl.system.MemoryUtil.memAlloc;
import static org.lwjgl.system.MemoryUtil.memFree;

// ===============================================================
// MissingTexture
// ===============================================================

/**
 * Generates the engine's missing-texture placeholder: the classic 16×16
 * magenta-and-black checkerboard, returned as encoded PNG bytes so it flows
 * through the exact same decode path as a real texture.
 *
 * <p>Producing it as PNG rather than raw pixels keeps {@link VulkanTexture} the
 * single decode entry point and lets the bindless table treat the fallback as
 * just another texture occupying slot 0.
 */
final class MissingTexture {

    private static final int SIZE = 16;
    private static final int CELL = 8;

    private MissingTexture() {
    }

    /**
     * @return PNG-encoded bytes of the missing-texture checkerboard.
     * @throws RenderInitException if PNG encoding fails.
     */
    static byte[] pngBytes() {
        ByteBuffer rgba = memAlloc(SIZE * SIZE * 4);
        try {
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    boolean magenta = ((x / CELL) + (y / CELL)) % 2 == 0;
                    int i = (y * SIZE + x) * 4;
                    rgba.put(i, (byte) (magenta ? 0xFF : 0x00));
                    rgba.put(i + 1, (byte) 0x00);
                    rgba.put(i + 2, (byte) (magenta ? 0xFF : 0x00));
                    rgba.put(i + 3, (byte) 0xFF);
                }
            }
            return encodePng(rgba);
        } finally {
            memFree(rgba);
        }
    }

    private static byte[] encodePng(ByteBuffer rgba) {
        byte[][] captured = new byte[1][];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            boolean ok = STBImageWrite.stbi_write_png_to_func(
                    (context, data, size) -> {
                        byte[] out = new byte[size];
                        for (int i = 0; i < size; i++) {
                            out[i] = org.lwjgl.system.MemoryUtil.memGetByte(data + i);
                        }
                        captured[0] = out;
                    },
                    0L, SIZE, SIZE, 4, rgba, SIZE * 4);
            if (!ok || captured[0] == null) {
                throw new RenderInitException(
                        "[Texture] - Error - Failed to encode the missing-texture PNG");
            }
        }
        return captured[0];
    }
}
