package engine.helios.rendering.rendering.frame;

import org.joml.Matrix4f;

// ===============================================================
// BonePalette
// ===============================================================

/**
 * The frame's bone matrices, laid out as the skinned vertex shader reads them.
 *
 * <p>Every skinned entity reserves a run of slots and writes one matrix per
 * bone; the run's base travels with the draw as a push constant and the shader
 * indexes from there. Reserving rather than keying by model is what lets two
 * characters wearing the same rig hold different poses in the same frame.
 *
 * <p><b>A slot is three {@code vec4}s holding the matrix's first three rows</b>,
 * which is a {@code mat3x4} in GLSL and {@value #BYTES_PER_BONE} bytes under
 * std430. The fourth row of an affine transform is always {@code (0,0,0,1)} and
 * is not stored. Storing columns instead &mdash; a {@code mat4x3} &mdash; would
 * pad each of four {@code vec3}s to sixteen bytes and cost 64.
 *
 * <p>Filled on the frame side rather than in the backend, so the entity stage
 * writes float arrays and never names a Vulkan type; the backend copies the
 * array into mapped memory while recording, exactly as {@link UiDrawData} is
 * copied by the UI pass.
 */
public final class BonePalette {

    /** Floats per bone: three rows of four. */
    public static final int FLOATS_PER_BONE = 12;

    /** Bytes per bone under std430, which is what the buffer is sized in. */
    public static final int BYTES_PER_BONE = FLOATS_PER_BONE * Float.BYTES;

    /**
     * Bones the palette holds in one frame &mdash; 768 KB, comfortably above the
     * 300 entities at 60 bones the batched path is budgeted for.
     */
    public static final int MAX_BONES = 16384;

    private final float[] matrices = new float[MAX_BONES * FLOATS_PER_BONE];
    private int used = 0;

    /**
     * Reserves a contiguous run of slots.
     *
     * @param bones how many bones the entity poses.
     * @return the base slot, or {@code -1} when the palette is full.
     */
    public int reserve(int bones) {
        if (bones <= 0 || used + bones > MAX_BONES) {
            return -1;
        }
        int base = used;
        used += bones;
        return base;
    }

    /**
     * Writes one bone's posed matrix into a reserved slot.
     *
     * @param slot   the absolute slot index, within a run from {@link #reserve}.
     * @param matrix the bone's model-space matrix.
     */
    public void set(int slot, Matrix4f matrix) {
        int at = slot * FLOATS_PER_BONE;
        matrices[at] = matrix.m00();
        matrices[at + 1] = matrix.m10();
        matrices[at + 2] = matrix.m20();
        matrices[at + 3] = matrix.m30();
        matrices[at + 4] = matrix.m01();
        matrices[at + 5] = matrix.m11();
        matrices[at + 6] = matrix.m21();
        matrices[at + 7] = matrix.m31();
        matrices[at + 8] = matrix.m02();
        matrices[at + 9] = matrix.m12();
        matrices[at + 10] = matrix.m22();
        matrices[at + 11] = matrix.m32();
    }

    /** @return how many slots have been reserved this frame. */
    public int size() {
        return used;
    }

    /** @return the backing floats; only the first {@code size() * FLOATS_PER_BONE} are live. */
    public float[] floats() {
        return matrices;
    }

    /**
     * Drops every reservation without clearing the floats, which the next frame
     * overwrites before reading.
     */
    public void reset() {
        this.used = 0;
    }
}
