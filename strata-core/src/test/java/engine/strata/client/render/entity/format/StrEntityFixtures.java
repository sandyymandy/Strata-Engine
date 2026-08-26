package engine.strata.client.render.entity.format;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// ===============================================================
// StrEntityFixtures
// ===============================================================

/**
 * Builds {@code .strentity} files in memory, so the reader can be tested without
 * one on disk.
 *
 * <h2>What this does and does not prove</h2>
 *
 * <p>The layout here is transcribed field by field from the Blockbench plugin's
 * {@code compile()}, which is the only authority on the format. That makes it a
 * second, independent transcription &mdash; but of the same source. If the
 * plugin was misread, the misreading lives in both this writer and the reader it
 * tests, and every assertion still passes.
 *
 * <p>So these tests prove the reader is self-consistent, handles every version,
 * and rejects malformed input. They do <em>not</em> prove it agrees with
 * Blockbench &mdash; that was settled separately, by loading a real export.
 */
final class StrEntityFixtures {

    private StrEntityFixtures() {
    }

    // ===============================================================
    // Little-endian writer
    // ===============================================================

    /**
     * Mirrors the plugin's {@code BinaryWriter}: little-endian, length-prefixed
     * strings, no padding anywhere.
     */
    static final class Writer {

        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Writer u8(int v) {
            out.write(v & 0xFF);
            return this;
        }

        Writer u16(int v) {
            return raw(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort((short) v).array());
        }

        Writer i16(int v) {
            return u16(v);
        }

        Writer u32(int v) {
            return raw(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(v).array());
        }

        Writer f32(float v) {
            return raw(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                    .putFloat(v).array());
        }

        Writer vec3(float x, float y, float z) {
            return f32(x).f32(y).f32(z);
        }

        Writer string(String s) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            return u16(bytes.length).raw(bytes);
        }

        Writer fixedString(String s, int length) {
            byte[] padded = new byte[length];
            byte[] bytes = s.getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(bytes, 0, padded, 0, Math.min(bytes.length, length));
            return raw(padded);
        }

        Writer raw(byte[] bytes) {
            out.writeBytes(bytes);
            return this;
        }

        byte[] toBytes() {
            return out.toByteArray();
        }

        int size() {
            return out.size();
        }
    }

    // ===============================================================
    // Model builder
    // ===============================================================

    /**
     * Assembles a model one block at a time, interning strings the way the
     * exporter does so indices line up.
     */
    static final class Model {

        private final int version;
        private final Map<String, Integer> stringIndex = new LinkedHashMap<>();
        private final List<byte[]> textures = new ArrayList<>();
        private final List<byte[]> groupBones = new ArrayList<>();
        private final List<byte[]> meshes = new ArrayList<>();
        private final List<byte[]> cuboids = new ArrayList<>();
        private final List<byte[]> armatures = new ArrayList<>();

        private float[] boundsMin = {0, 0, 0};
        private float[] boundsMax = {0, 0, 0};
        private int skinIndex = -1;

        Model(int version) {
            this.version = version;
        }

        /** Interns a string, returning its table index. */
        int str(String s) {
            return stringIndex.computeIfAbsent(s, key -> stringIndex.size());
        }

        Model modelId(String id) {
            str(id);
            return this;
        }

        Model skin(String skinId) {
            this.skinIndex = str(skinId);
            return this;
        }

        Model bounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
            this.boundsMin = new float[] {minX, minY, minZ};
            this.boundsMax = new float[] {maxX, maxY, maxZ};
            return this;
        }

        Model texture(String name, int width, int height) {
            return texture(name, width, height, width, height);
        }

        /**
         * Adds a texture whose UV grid differs from its pixel size, which is the
         * case the engine used to get wrong.
         */
        Model texture(String name, int width, int height, int uvWidth, int uvHeight) {
            Writer w = new Writer().u16(str(name)).u16(width).u16(height);
            if (version >= 510) {
                w.u16(uvWidth).u16(uvHeight);
            }
            textures.add(w.toBytes());
            return this;
        }

        /**
         * Adds a group bone.
         *
         * @param elements pairs of {kind, index}; kind 0 is a mesh, 1 a cuboid.
         */
        Model groupBone(String name, int parentIndex, float[] pivot, float[] rotation,
                        boolean hidden, int[]... elements) {
            Writer w = new Writer()
                    .u16(str(name)).i16(parentIndex)
                    .vec3(pivot[0], pivot[1], pivot[2])
                    .vec3(rotation[0], rotation[1], rotation[2])
                    .u8(hidden ? 1 : 0)
                    .u16(elements.length);
            for (int[] element : elements) {
                w.u8(element[0]).u16(element[1]);
            }
            groupBones.add(w.toBytes());
            return this;
        }

        /**
         * Adds a mesh.
         *
         * @param positions     flat xyz triples.
         * @param faces         each entry is corner vertex indices.
         * @param uvs           parallel to {@code faces}; each entry is u,v per corner.
         * @param armatureIndex {@code -1} for an unskinned mesh.
         * @param skin          per-vertex {boneIndex, weightBits} pairs, or {@code null}.
         */
        Model mesh(String name, int textureIndex, float[] origin, float[] rotation,
                   boolean hidden, boolean smooth, int armatureIndex,
                   float[] positions, List<int[]> faces, List<float[]> uvs,
                   List<float[]> skin) {
            boolean skinned = skin != null;
            int flags = (hidden ? 1 : 0) | (smooth ? 2 : 0) | (skinned ? 4 : 0);

            Writer w = new Writer()
                    .u16(str(name)).u16(textureIndex)
                    .vec3(origin[0], origin[1], origin[2])
                    .vec3(rotation[0], rotation[1], rotation[2])
                    .u8(flags);
            if (version >= 300) {
                w.i16(armatureIndex);
            }
            int vertexCount = positions.length / 3;
            w.u32(vertexCount).u32(faces.size());
            for (float p : positions) {
                w.f32(p);
            }
            for (int f = 0; f < faces.size(); f++) {
                int[] corners = faces.get(f);
                float[] faceUvs = uvs.get(f);
                w.u8(corners.length);
                for (int c = 0; c < corners.length; c++) {
                    w.u32(corners[c]).f32(faceUvs[c * 2]).f32(faceUvs[c * 2 + 1]);
                }
            }
            if (skinned && version >= 300) {
                for (float[] perVertex : skin) {
                    int influences = perVertex.length / 2;
                    w.u8(influences);
                    for (int k = 0; k < influences; k++) {
                        w.u16((int) perVertex[k * 2]).f32(perVertex[k * 2 + 1]);
                    }
                }
            }
            meshes.add(w.toBytes());
            return this;
        }

        /**
         * Adds a cuboid.
         *
         * @param faces each entry is {faceId, u1, v1, u2, v2, uvRotation}.
         */
        Model cuboid(String name, int textureIndex, float[] origin, float[] rotation,
                     float[] from, float[] to, float inflate, boolean hidden,
                     float[]... faces) {
            Writer w = new Writer()
                    .u16(str(name)).u16(textureIndex)
                    .vec3(origin[0], origin[1], origin[2])
                    .vec3(rotation[0], rotation[1], rotation[2])
                    .vec3(from[0], from[1], from[2])
                    .vec3(to[0], to[1], to[2])
                    .f32(inflate)
                    .u8(hidden ? 1 : 0)
                    .u8(faces.length);
            for (float[] face : faces) {
                w.u8((int) face[0])
                        .f32(face[1]).f32(face[2]).f32(face[3]).f32(face[4])
                        .u8((int) face[5]);
            }
            cuboids.add(w.toBytes());
            return this;
        }

        /**
         * Adds an armature.
         *
         * @param bones each entry is {name, parentIndex, head[3], rotation[3], length, flags}.
         */
        Model armature(String name, float[] origin, int parentGroupBoneIndex,
                       boolean physics, List<Object[]> bones) {
            Writer w = new Writer()
                    .u16(str(name))
                    .vec3(origin[0], origin[1], origin[2]);
            if (version >= 301) {
                w.i16(parentGroupBoneIndex);
            }
            if (version >= 511) {
                w.u8(physics ? 1 : 0);
            }
            w.u16(bones.size());
            for (Object[] bone : bones) {
                float[] head = (float[]) bone[2];
                float[] rotation = (float[]) bone[3];
                w.u16(str((String) bone[0]))
                        .i16((Integer) bone[1])
                        .vec3(head[0], head[1], head[2])
                        .vec3(rotation[0], rotation[1], rotation[2])
                        .f32((Float) bone[4])
                        .u8((Integer) bone[5]);
            }
            armatures.add(w.toBytes());
            return this;
        }

        // ===============================================================
        // Assembly
        // ===============================================================

        byte[] build() {
            Writer strings = new Writer();
            for (String s : stringIndex.keySet()) {
                strings.string(s);
            }

            Writer w = new Writer();
            w.fixedString("STRM", 4)
                    .u16(version)
                    .u16(0)
                    .u16(stringIndex.size())
                    .u16(textures.size())
                    .u16(groupBones.size())
                    .u16(meshes.size())
                    .u16(cuboids.size());
            if (version >= 300) {
                w.u16(armatures.size());
            }
            w.u32(strings.size())
                    .vec3(boundsMin[0], boundsMin[1], boundsMin[2])
                    .vec3(boundsMax[0], boundsMax[1], boundsMax[2]);
            /* Only v4.0 ever wrote a skin reference; v5.0 gave the bytes back. */
            if (version >= 400 && version < 500) {
                w.u16(Math.max(skinIndex, 0));
            }
            int reserved = version >= 500 ? 16
                    : version >= 400 ? 14 : version >= 300 ? 16 : 18;
            for (int i = 0; i < reserved; i++) {
                w.u8(0);
            }

            w.raw(strings.toBytes());
            for (byte[] block : textures) {
                w.raw(block);
            }
            for (byte[] block : groupBones) {
                w.raw(block);
            }
            for (byte[] block : meshes) {
                w.raw(block);
            }
            for (byte[] block : cuboids) {
                w.raw(block);
            }
            for (byte[] block : armatures) {
                w.raw(block);
            }
            return w.toBytes();
        }
    }

    // ===============================================================
    // Ready-made models
    // ===============================================================

    /** The smallest thing that is still a model: a header, one string, nothing else. */
    static byte[] empty(int version) {
        return new Model(version).modelId("strata:empty").build();
    }

    /**
     * A rigid model in the Bedrock style: one group bone carrying one cuboid.
     * The shape every version can express, so it is the one used to prove the
     * header layouts agree.
     */
    static byte[] singleCuboid(int version) {
        Model model = new Model(version).modelId("strata:box").bounds(-4, 0, -4, 4, 16, 4);
        if (version >= 400) {
            model.skin("strata:skins/box");
        }
        model.texture("body", 64, 64);
        model.cuboid("body_cuboid_0", 0,
                new float[] {0, 0, 0}, new float[] {0, 0, 0},
                new float[] {-4, 0, -4}, new float[] {4, 16, 4},
                0.25f, false,
                new float[] {0, 0, 0, 16, 16, 0},
                new float[] {4, 16, 0, 32, 16, 90});
        model.groupBone("root", -1, new float[] {0, 0, 0}, new float[] {0, 0, 0}, false,
                new int[] {1, 0});
        return model.build();
    }

    /**
     * A skinned model: an armature of two bones, parented to a group bone, with a
     * quad weighted across both. Only expressible from v3.0.
     */
    static byte[] skinnedQuad(int version) {
        Model model = new Model(version).modelId("strata:rig").bounds(-1, 0, 0, 1, 8, 0);
        if (version >= 400) {
            model.skin("strata:skins/rig");
        }
        model.texture("hair", 32, 32);
        model.groupBone("head", -1, new float[] {0, 8, 0}, new float[] {0, 0, 0}, false,
                new int[] {0, 0});
        model.mesh("hair_mesh", 0,
                new float[] {0, 0, 0}, new float[] {0, 0, 0},
                false, true, 0,
                new float[] {-1, 0, 0, 1, 0, 0, 1, 8, 0, -1, 8, 0},
                List.of(new int[] {0, 1, 2, 3}),
                List.of(new float[] {0, 0, 16, 0, 16, 16, 0, 16}),
                List.of(
                        new float[] {0, 1.0f},
                        new float[] {0, 1.0f},
                        new float[] {0, 0.5f, 1, 0.5f},
                        new float[] {1, 1.0f}));
        /*
         * Before 511 a bone said "simulated" with bit 1 of its own flags; from 511 the
         * armature says it, and a bone's flags carry visibility and nothing else. A
         * fixture that wrote the old bit at every version would be testing the reader
         * against a file no exporter of that version produces.
         */
        int simulated = version < 511 ? LEGACY_BONE_PHYSICS_BIT : 0;
        model.armature("hair_rig", new float[] {0, 8, 0}, 0, version >= 511, List.of(
                new Object[] {"ph_hair_root", -1, new float[] {0, 8, 0},
                        new float[] {0, 0, 0}, 4.0f, simulated},
                new Object[] {"ph_hair_tip", 0, new float[] {0, 12, 0},
                        new float[] {15, 0, 0}, 4.0f, simulated | 1}));
        return model.build();
    }

    /** Bit 1 of a bone's flags, which is what every version before 511 said this with. */
    private static final int LEGACY_BONE_PHYSICS_BIT = 2;

    /**
     * Two armatures at version 511: one the solver drives, one the animation does.
     *
     * <p>The bone names are deliberately ordinary. An armature that is tagged rather than
     * named {@code ph_} is the whole point, and a fixture whose bones were called
     * {@code ph_} anything could not tell the two apart.
     */
    static byte[] taggedArmatures() {
        Model model = new Model(511).modelId("strata:rig").bounds(-1, 0, 0, 1, 8, 0);
        model.skin("strata:skins/rig");
        model.texture("skin", 32, 32);
        model.groupBone("head", -1, new float[] {0, 8, 0}, new float[] {0, 0, 0}, false);
        model.armature("neck_rig", new float[] {0, 8, 0}, 0, false, List.<Object[]>of(
                new Object[] {"neck", -1, new float[] {0, 8, 0},
                        new float[] {0, 0, 0}, 4.0f, 0}));
        model.armature("tail_rig", new float[] {0, 8, 0}, 0, true, List.of(
                new Object[] {"tail", -1, new float[] {0, 12, 0},
                        new float[] {0, 0, 0}, 4.0f, 0},
                new Object[] {"tail_tip", 0, new float[] {0, 16, 0},
                        new float[] {0, 0, 0}, 4.0f, 0}));
        return model.build();
    }

    /** Wraps a payload in the legacy JSON envelope earlier exporters wrote. */
    static byte[] legacyEnvelope(byte[] payload) {
        String json = "{\"strentity_version\":\"4.0\",\"binary\":\""
                + java.util.Base64.getEncoder().encodeToString(payload) + "\"}";
        return json.getBytes(StandardCharsets.UTF_8);
    }
}
