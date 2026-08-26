package engine.strata.client.render.entity.format;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import engine.strata.client.render.entity.format.RawModel.RawArmature;
import engine.strata.client.render.entity.format.RawModel.RawBone;
import engine.strata.client.render.entity.format.RawModel.RawCuboid;
import engine.strata.client.render.entity.format.RawModel.RawCuboidFace;
import engine.strata.client.render.entity.format.RawModel.RawElement;
import engine.strata.client.render.entity.format.RawModel.RawFace;
import engine.strata.client.render.entity.format.RawModel.RawGroupBone;
import engine.strata.client.render.entity.format.RawModel.RawInfluence;
import engine.strata.client.render.entity.format.RawModel.RawMesh;
import engine.strata.client.render.entity.format.RawModel.RawTexture;
import engine.strata.api.version.Compatibility;
import engine.strata.common.asset.AssetVersion;
import engine.strata.common.util.CoreLogger;
import engine.strata.common.util.Vec3f;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

// ===============================================================
// StrEntityReader
// ===============================================================

/**
 * Reads a {@code .strentity} file into a {@link RawModel}.
 *
 * <p>The format is little-endian binary behind a four-byte {@code STRM} magic,
 * laid out as a header, a string table, and then one block per element kind:
 *
 * <pre>
 *   [HEADER 64 bytes]
 *   [STRING TABLE]      uint16-length-prefixed UTF-8, indexed everywhere else
 *   [TEXTURES]          name index, width, height
 *   [GROUP BONES]       the Bedrock-style hierarchy; geometry hangs off bones
 *   [MESHES]            free-form; skinned ones carry per-vertex influences
 *   [CUBOIDS]           boxes with per-face UV rectangles
 *   [ARMATURES]         weighted skeletons, v3.0 and later
 * </pre>
 *
 * <h2>Five versions, all still readable</h2>
 *
 * <p>The exporter has changed the layout four times and every published version is
 * still in the wild, so all five parse:
 *
 * <ul>
 *   <li><b>200</b> &mdash; no armature count in the header, and no
 *       {@code armatureIndex} on a mesh record. Nothing is skinned.</li>
 *   <li><b>300</b> &mdash; armature count enters the header at byte 18, pushing
 *       the string-table size to byte 20, and meshes gain {@code armatureIndex}
 *       after their flags.</li>
 *   <li><b>301</b> &mdash; armature records gain {@code parentGroupBoneIndex},
 *       which is what lets an armature hang off a group bone.</li>
 *   <li><b>400</b> &mdash; the header spends two reserved bytes on the string
 *       index of the companion {@code .strskin}.</li>
 *   <li><b>500</b> &mdash; that reference is removed again, and a model names no
 *       materials at all. Which skin something wears is resolved from the model's
 *       own identifier at load, so a model can be renamed or reskinned without
 *       being re-exported.</li>
 *   <li><b>510</b> &mdash; texture records gain the UV grid size. Face coordinates
 *       were always measured against that grid rather than against image pixels,
 *       and the two only coincide when a texture is unwrapped at its own
 *       resolution, so until now the file did not say what its own UVs meant.</li>
 * </ul>
 *
 * <p>The header stays 64 bytes wide in every version; what changes is how much
 * of it is reserved. Reading the reserved tail by <em>count</em> rather than
 * seeking to a fixed offset is what keeps the five paths a handful of conditionals
 * instead of five separate parsers.
 *
 * <h2>The container, and the one before it</h2>
 *
 * <p>A {@code .strentity} is raw binary. It has not always been: earlier
 * exporters wrapped the same bytes in a JSON envelope with the payload
 * base64-encoded inside, because the Blockbench codec declared no read type and
 * every opened file went through a JSON parse. Files in that shape still exist,
 * so they are still read &mdash; detected by the absence of the magic, since a
 * raw file opens with {@code STRM} and an envelope opens with a brace. Only raw
 * binary is written.
 */
public final class StrEntityReader {

    private static final Logger LOG = CoreLogger.get(StrEntityReader.class);

    /** The magic every model opens with, in both containers, once unwrapped. */
    private static final String MAGIC = "STRM";

    /** The header is this wide in every version; only its reserved tail moves. */
    private static final int HEADER_BYTES = 64;

    /** The first version whose armature records carry a flags byte. */
    private static final int VERSION_WITH_ARMATURE_FLAGS = 511;

    /** Bit 0 of an armature's flags: simulated rather than animation-driven. */
    private static final int ARMATURE_FLAG_PHYSICS = 1;

    /** Bit 1 of a bone's flags, which is how older files said the same thing. */
    private static final int LEGACY_BONE_PHYSICS_BIT = 2;

    /** The first version whose texture records carry the UV grid size. */
    private static final int VERSION_UV_GRID = 510;

    /**
     * Bytes of header reserved after the last live field, by version. The three
     * numbers are what keep the header exactly {@link #HEADER_BYTES} wide as
     * fields were added to it.
     */
    private static final int RESERVED_V500 = 16;
    private static final int RESERVED_V400 = 14;
    private static final int RESERVED_V300 = 16;
    private static final int RESERVED_V200 = 18;

    private StrEntityReader() {
    }

    // ===============================================================
    // Entry points
    // ===============================================================

    /**
     * Reads a model from a stream, closing it.
     *
     * @param stream the file's bytes.
     * @param source the file's name or path, quoted in any error.
     * @return the parsed model.
     * @throws EntityModelFormatException if the bytes are not a readable model.
     */
    public static RawModel read(InputStream stream, String source) {
        byte[] bytes;
        try (InputStream in = stream) {
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new EntityModelFormatException(
                    "\"" + source + "\" could not be read from disk", e);
        }
        return read(bytes, source);
    }

    /**
     * Reads a model from bytes already in memory.
     *
     * @param bytes  the complete file contents, in either container.
     * @param source the file's name or path, quoted in any error.
     * @return the parsed model.
     * @throws EntityModelFormatException if the bytes are not a readable model.
     */
    public static RawModel read(byte[] bytes, String source) {
        if (bytes == null || bytes.length == 0) {
            throw new EntityModelFormatException("\"" + source + "\" is empty");
        }
        byte[] payload = hasMagic(bytes) ? bytes : unwrapLegacyEnvelope(bytes, source);
        RawModel model = parse(new BinaryInput(payload, source), source);

        LOG.debug("Read {} (v{}): {} bone(s), {} mesh(es), {} cuboid(s), {} armature(s)",
                source, model.version(), model.groupBones().size(), model.meshes().size(),
                model.cuboids().size(), model.armatures().size());
        return model;
    }

    // ===============================================================
    // Container
    // ===============================================================

    /**
     * Reports whether the buffer opens with the {@code STRM} magic.
     *
     * <p>Tested on the bytes rather than by decoding to text first: deciding
     * which container this is should not cost a UTF-8 pass over a model that may
     * be megabytes of geometry, when four bytes answer it.
     */
    private static boolean hasMagic(byte[] bytes) {
        return bytes.length >= 4
                && bytes[0] == 'S' && bytes[1] == 'T' && bytes[2] == 'R' && bytes[3] == 'M';
    }

    /**
     * Unwraps a legacy JSON-enveloped model into its payload bytes.
     *
     * <p>Reported against the file rather than as a bare JSON error, because the
     * realistic way to arrive here is a file that is neither container &mdash; a
     * truncated download, or something renamed to {@code .strentity} that never
     * was one &mdash; and a syntax error at character 0 names none of that.
     */
    private static byte[] unwrapLegacyEnvelope(byte[] bytes, String source) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        JsonObject envelope;
        try {
            envelope = JsonParser.parseString(text).getAsJsonObject();
        } catch (JsonSyntaxException | IllegalStateException e) {
            throw new EntityModelFormatException("\"" + source + "\" is neither raw " + MAGIC
                    + " binary nor a legacy JSON envelope; it may be truncated, or not a "
                    + "Strata entity model at all", e);
        }
        if (!envelope.has("binary") || !envelope.get("binary").isJsonPrimitive()) {
            throw new EntityModelFormatException("\"" + source + "\" parsed as JSON but carries "
                    + "no \"binary\" payload; a legacy envelope holds the base64 model there");
        }
        byte[] payload;
        try {
            payload = Base64.getDecoder().decode(envelope.get("binary").getAsString());
        } catch (IllegalArgumentException e) {
            throw new EntityModelFormatException(
                    "\"" + source + "\" has a \"binary\" payload that is not valid base64", e);
        }
        if (!hasMagic(payload)) {
            throw new EntityModelFormatException("\"" + source + "\" unwrapped to something that "
                    + "does not begin with " + MAGIC + "; the envelope holds the wrong payload");
        }
        LOG.info("Read {} from the legacy JSON container; re-exporting it writes plain binary",
                source);
        return payload;
    }

    // ===============================================================
    // Header
    // ===============================================================

    private static RawModel parse(BinaryInput in, String source) {
        String magic = in.fixedString(4, "magic number");
        if (!MAGIC.equals(magic)) {
            throw in.fail("does not begin with " + MAGIC + " (found \"" + magic
                    + "\"); it is not a Strata entity model");
        }

        int version = in.u16("format version");
        Compatibility verdict = AssetVersion.ENTITY_MODEL.check(version);
        if (!verdict.isReadable()) {
            throw in.fail(AssetVersion.ENTITY_MODEL.explain(version, verdict));
        }
        in.u16("header flags");

        int stringCount = in.u16("string count");
        int textureCount = in.u16("texture count");
        int groupBoneCount = in.u16("group bone count");
        int meshCount = in.u16("mesh count");
        int cuboidCount = in.u16("cuboid count");

        /*
         * v3.0 spent the first two reserved bytes on this. In a v2.0 file those
         * bytes are the low half of the string-table size, so reading them here
         * would consume it and leave every subsequent field two bytes adrift —
         * the failure mode being a plausible-looking model with nonsense in it.
         */
        int armatureCount = version >= 300 ? in.u16("armature count") : 0;

        in.u32("string table size");
        Vec3f boundsMin = in.vec3("bounds minimum");
        Vec3f boundsMax = in.vec3("bounds maximum");

        /*
         * Only v4.0 wrote a skin reference. v5.0 gave those two bytes back, so reading
         * them in a v5.0 file would consume the first two reserved bytes and leave the
         * string table two bytes adrift — the same failure mode the armature count has.
         */
        int skinIndex = version >= 400 && version < 500 ? in.u16("skin index") : -1;

        int reserved = version >= 500 ? RESERVED_V500
                : version >= 400 ? RESERVED_V400
                : version >= 300 ? RESERVED_V300 : RESERVED_V200;
        in.skip(reserved, "reserved header bytes");

        if (in.position() != HEADER_BYTES) {
            throw in.fail("read a " + in.position() + "-byte header for version " + version
                    + "; every version's header is exactly " + HEADER_BYTES + " bytes, so the"
                    + " version-specific layout above is wrong");
        }

        List<String> strings = readStringTable(in, stringCount);

        return new RawModel(
                version,
                strings.isEmpty() ? null : strings.get(0),
                skinIndex >= 0 ? resolve(in, strings, skinIndex, "skin reference") : null,
                boundsMin,
                boundsMax,
                Collections.unmodifiableList(strings),
                readTextures(in, textureCount, strings, version),
                readGroupBones(in, groupBoneCount, strings),
                readMeshes(in, meshCount, strings, version),
                readCuboids(in, cuboidCount, strings),
                readArmatures(in, armatureCount, strings, version));
    }

    /**
     * Reads the string table every other record indexes into.
     *
     * <p>By the exporter's convention the model's own identifier is written
     * first and so occupies index 0. That is a convention rather than a header
     * field, which is why {@link RawModel#modelId()} is documented as
     * informational: an engine loads a model by the path it asked for, not by
     * what the file calls itself.
     */
    private static List<String> readStringTable(BinaryInput in, int count) {
        in.plausibleCount(count, 2, "strings");
        List<String> strings = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            strings.add(in.string("string " + i));
        }
        return strings;
    }

    /**
     * Resolves a string-table index, failing rather than substituting.
     *
     * <p>An index past the table means the file's own cross-references are
     * inconsistent, and a placeholder name would carry that corruption forward
     * into a model that loads and is quietly wrong.
     */
    private static String resolve(BinaryInput in, List<String> strings, int index, String what) {
        if (index < 0 || index >= strings.size()) {
            throw in.fail("names " + what + " with string index " + index
                    + ", but the string table holds " + strings.size() + " entries");
        }
        return strings.get(index);
    }

    // ===============================================================
    // Blocks
    // ===============================================================

    private static List<RawTexture> readTextures(
            BinaryInput in, int count, List<String> strings, int version) {
        in.plausibleCount(count, 6, "textures");
        List<RawTexture> textures = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = resolve(in, strings, in.u16("texture " + i + " name"), "texture " + i);
            int width = in.u16("texture width");
            int height = in.u16("texture height");

            /*
             * Before v5.1 the UV grid was not recorded and the pixel size had to stand in
             * for it. That is right whenever a texture was unwrapped at its own
             * resolution and silently wrong otherwise, which is exactly why the field
             * exists now — but it remains the only answer an older file can give.
             */
            boolean hasUvGrid = version >= VERSION_UV_GRID;
            int uvWidth = hasUvGrid ? in.u16("texture uv width") : width;
            int uvHeight = hasUvGrid ? in.u16("texture uv height") : height;

            textures.add(new RawTexture(name, width, height, uvWidth, uvHeight));
        }
        return Collections.unmodifiableList(textures);
    }

    private static List<RawGroupBone> readGroupBones(
            BinaryInput in, int count, List<String> strings) {
        in.plausibleCount(count, 30, "group bones");
        List<RawGroupBone> bones = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = resolve(in, strings, in.u16("bone " + i + " name"), "bone " + i);
            int parentIndex = in.i16("bone " + i + " parent");
            Vec3f pivot = in.vec3("bone " + i + " pivot");
            Vec3f rotation = in.vec3("bone " + i + " rotation");
            boolean hidden = (in.u8("bone " + i + " flags") & 1) != 0;

            int elementCount = in.plausibleCount(
                    in.u16("bone " + i + " element count"), 3, "elements");
            List<RawElement> elements = new ArrayList<>(elementCount);
            for (int e = 0; e < elementCount; e++) {
                elements.add(new RawElement(
                        in.u8("element kind"), in.u16("element index")));
            }
            bones.add(new RawGroupBone(name, parentIndex, pivot, rotation, hidden,
                    Collections.unmodifiableList(elements)));
        }
        return Collections.unmodifiableList(bones);
    }

    private static List<RawMesh> readMeshes(
            BinaryInput in, int count, List<String> strings, int version) {
        in.plausibleCount(count, 33, "meshes");
        List<RawMesh> meshes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = resolve(in, strings, in.u16("mesh " + i + " name"), "mesh " + i);
            int textureIndex = in.u16("mesh " + i + " texture");
            Vec3f origin = in.vec3("mesh " + i + " origin");
            Vec3f rotation = in.vec3("mesh " + i + " rotation");
            int flags = in.u8("mesh " + i + " flags");

            /* v2.0 meshes have no armature field, and nothing in a v2.0 file is skinned. */
            int armatureIndex = version >= 300 ? in.i16("mesh " + i + " armature") : -1;
            boolean skinned = (flags & 4) != 0 && version >= 300;

            int vertexCount = in.plausibleCount(in.u32("mesh " + i + " vertex count"), 12,
                    "mesh vertices");
            int faceCount = in.plausibleCount(in.u32("mesh " + i + " face count"), 1, "mesh faces");

            float[] positions = in.vec3Array(vertexCount, "mesh " + i + " vertices");
            List<RawFace> faces = readFaces(in, faceCount, vertexCount, i);
            List<List<RawInfluence>> skin = skinned
                    ? readSkin(in, vertexCount, i)
                    : List.of();

            meshes.add(new RawMesh(name, textureIndex, origin, rotation,
                    (flags & 1) != 0, (flags & 2) != 0, armatureIndex,
                    positions, faces, skin));
        }
        return Collections.unmodifiableList(meshes);
    }

    private static List<RawFace> readFaces(
            BinaryInput in, int faceCount, int vertexCount, int meshIndex) {
        List<RawFace> faces = new ArrayList<>(faceCount);
        for (int f = 0; f < faceCount; f++) {
            int corners = in.plausibleCount(
                    in.u8("mesh " + meshIndex + " face " + f + " corner count"), 12, "face corners");
            if (corners < 3) {
                throw in.fail("has mesh " + meshIndex + " face " + f + " with " + corners
                        + " corner(s); a face needs at least three");
            }
            int[] indices = new int[corners];
            float[] uvs = new float[corners * 2];
            for (int c = 0; c < corners; c++) {
                int vertexIndex = in.u32("face corner vertex index");
                if (vertexIndex >= vertexCount) {
                    throw in.fail("has mesh " + meshIndex + " face " + f + " referencing vertex "
                            + vertexIndex + " of " + vertexCount);
                }
                indices[c] = vertexIndex;
                uvs[c * 2] = in.f32("face corner u");
                uvs[c * 2 + 1] = in.f32("face corner v");
            }
            faces.add(new RawFace(indices, uvs));
        }
        return Collections.unmodifiableList(faces);
    }

    /**
     * Reads per-vertex influences, which follow the face block on a skinned mesh.
     *
     * <p>Read exactly as authored. The exporter caps influences at four, sorts
     * them by weight and normalises them to sum to one; re-doing any of that
     * here would mask an exporter that had stopped.
     */
    private static List<List<RawInfluence>> readSkin(
            BinaryInput in, int vertexCount, int meshIndex) {
        List<List<RawInfluence>> skin = new ArrayList<>(vertexCount);
        for (int v = 0; v < vertexCount; v++) {
            int influenceCount = in.plausibleCount(
                    in.u8("mesh " + meshIndex + " vertex " + v + " influence count"),
                    6, "vertex influences");
            List<RawInfluence> influences = new ArrayList<>(influenceCount);
            for (int k = 0; k < influenceCount; k++) {
                influences.add(new RawInfluence(
                        in.u16("influence bone"), in.f32("influence weight")));
            }
            skin.add(Collections.unmodifiableList(influences));
        }
        return Collections.unmodifiableList(skin);
    }

    private static List<RawCuboid> readCuboids(BinaryInput in, int count, List<String> strings) {
        in.plausibleCount(count, 55, "cuboids");
        List<RawCuboid> cuboids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = resolve(in, strings, in.u16("cuboid " + i + " name"), "cuboid " + i);
            int textureIndex = in.u16("cuboid " + i + " texture");
            Vec3f origin = in.vec3("cuboid " + i + " origin");
            Vec3f rotation = in.vec3("cuboid " + i + " rotation");
            Vec3f from = in.vec3("cuboid " + i + " from");
            Vec3f to = in.vec3("cuboid " + i + " to");
            float inflate = in.f32("cuboid " + i + " inflate");
            boolean hidden = (in.u8("cuboid " + i + " flags") & 1) != 0;

            int faceCount = in.plausibleCount(
                    in.u8("cuboid " + i + " face count"), 18, "cuboid faces");
            List<RawCuboidFace> faces = new ArrayList<>(faceCount);
            for (int f = 0; f < faceCount; f++) {
                int faceId = in.u8("cuboid face id");
                if (faceId > 5) {
                    throw in.fail("has cuboid " + i + " naming face " + faceId
                            + "; a box has six faces, numbered 0 to 5");
                }
                faces.add(new RawCuboidFace(faceId,
                        in.f32("face u1"), in.f32("face v1"),
                        in.f32("face u2"), in.f32("face v2"),
                        in.u8("face uv rotation")));
            }
            cuboids.add(new RawCuboid(name, textureIndex, origin, rotation, from, to,
                    inflate, hidden, Collections.unmodifiableList(faces)));
        }
        return Collections.unmodifiableList(cuboids);
    }

    private static List<RawArmature> readArmatures(
            BinaryInput in, int count, List<String> strings, int version) {
        if (count == 0) {
            return List.of();
        }
        in.plausibleCount(count, 16, "armatures");
        List<RawArmature> armatures = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = resolve(in, strings, in.u16("armature " + i + " name"), "armature " + i);
            Vec3f origin = in.vec3("armature " + i + " origin");

            /* v3.1 added this; in a v3.0 file every armature is an outliner root. */
            int parentGroupBone = version >= 301 ? in.i16("armature " + i + " parent bone") : -1;

            /*
             * Whether the whole armature is simulated rather than posed. An armature is
             * the unit here because that is what the decision is about: a hair rig, a
             * tail, a cloak is either driven by the animation or by the solver, and a rig
             * where half a chain is keyed and half is simulated has no coherent pose.
             */
            boolean physics = version >= VERSION_WITH_ARMATURE_FLAGS
                    && (in.u8("armature " + i + " flags") & ARMATURE_FLAG_PHYSICS) != 0;

            int boneCount = in.plausibleCount(
                    in.u16("armature " + i + " bone count"), 33, "armature bones");
            List<RawBone> bones = new ArrayList<>(boneCount);
            boolean legacyPhysics = false;
            for (int b = 0; b < boneCount; b++) {
                String boneName = resolve(in, strings,
                        in.u16("armature bone name"), "armature " + i + " bone " + b);
                int parentIndex = in.i16("armature bone parent");
                Vec3f head = in.vec3("armature bone head");
                Vec3f rotation = in.vec3("armature bone rotation");
                float length = in.f32("armature bone length");
                int boneFlags = in.u8("armature bone flags");
                /*
                 * Bit 1 was a per-bone physics flag, set by the exporter for a bone named
                 * ph_. In a file that predates the armature flag it is the only statement
                 * about simulation there is, so one bone carrying it simulates the
                 * armature it belongs to - which is what those rigs meant, since a ph_
                 * chain was always a whole armature.
                 */
                legacyPhysics |= version < VERSION_WITH_ARMATURE_FLAGS
                        && (boneFlags & LEGACY_BONE_PHYSICS_BIT) != 0;
                bones.add(new RawBone(boneName, parentIndex, head, rotation, length,
                        (boneFlags & 1) != 0));
            }
            armatures.add(new RawArmature(name, origin, parentGroupBone,
                    physics || legacyPhysics, Collections.unmodifiableList(bones)));
        }
        return Collections.unmodifiableList(armatures);
    }
}
