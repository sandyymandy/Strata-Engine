(function() {

  // ===============================================================
  // Version & BB5 Compat Aliases
  // ===============================================================

  const STRATA_FORMAT_VERSION = 5.1;

  /**
   * Version stamped into the {@code .strentity} binary header.
   * <p>
   * History: 511 let an armature say the solver drives it; 200 the original; 300 added
   * armatures; 301 gave an armature a parent
   * bone; 400 added a skin reference; <b>500 removed it again</b>. The parser still
   * reads every one of them, so nothing previously exported is orphaned.
   *
   * <p>The 4.1 move to a plain binary container did <em>not</em> move this number,
   * because the bytes were identical either way. Removing a header field does.
   *
   * <h3>Why the skin reference went</h3>
   *
   * A model naming its own skin welds the two together at export time: renaming the
   * model leaves it asking for a file under its old name, and one model can never
   * wear a second skin. Neither is what the pairing is for. The engine resolves a
   * skin from the model's own identifier instead, so geometry says nothing about
   * materials, and which skin something wears is decided when it is drawn rather
   * than when it was exported.
   */
  const STRATA_BINARY_VERSION = 511;

  /**
   * Version stamped into the {@code .stranim} binary header.
   * <p>
   * History: 1 the original.
   *
   * <p>A file of its own, with a version line of its own. It is deliberately not
   * tied to {@link STRATA_BINARY_VERSION}: geometry and animation change for
   * unrelated reasons, and a model re-exported for a UV fix has no business
   * invalidating the clips authored against it. The skeleton fingerprint is what
   * couples the two, and it couples them by shape rather than by version.
   * <p>
   * 1: clips, channels, keyframes, four interpolation modes. 2: a keyframe could carry an
   * easing. 3: easing removed - see {@link STRATA_KEY_FLAG_LEGACY_EASING}. Nothing ever
   * wrote one, so every version 2 file is byte-for-byte what version 1 wrote.
   */
  const STRATA_ANIM_VERSION = 3;

  /**
   * How a clip behaves when the playhead runs off its end. Mirrors Blockbench's
   * own {@code 'once' | 'loop' | 'hold'}, which is the only vocabulary the
   * timeline offers.
   */
  const STRATA_LOOP_MODES = { once: 0, loop: 1, hold: 2 };

  /**
   * Which of the two hierarchies a channel targets.
   * <p>
   * Both exist, both are real, and both may hold a bone of the same name — see
   * §4 of the render architecture. A channel that did not say which kind it
   * meant would bind to whichever the engine indexed first, which is a limb
   * rotating on the wrong rig with nothing in any log to say so.
   */
  const STRATA_TARGET_KINDS = { group: 0, armature: 1 };

  /**
   * An armature's flags byte: bit 0 says the armature is simulated rather than
   * animation-driven.
   * <p>
   * The armature is the unit, not the bone. A hair rig, a tail or a cloak is either
   * driven by the animation or by the solver, and a chain with half its bones keyed and
   * half simulated has no coherent pose to hand the renderer.
   */
  const STRATA_ARMATURE_FLAG_PHYSICS = 1;

  /** The first {@code .strentity} version whose armatures carry a flags byte. */
  const STRATA_VERSION_WITH_ARMATURE_FLAGS = 511;

  /**
   * The prefix that used to be the only way to say "physics".
   * <p>
   * Still read when importing a file older than the armature flag, where a bone carrying
   * the old per-bone bit simulates the armature it belongs to. Not written any more: an
   * armature says this about itself now, and a bone's name is what clips target.
   */
  const STRATA_PHYSICS_PREFIX = 'ph_';

  /** The transform channels Blockbench authors, in the order the engine indexes them. */
  const STRATA_PROPERTIES = { rotation: 0, position: 1, scale: 2 };

  /**
   * Interpolation modes, matching {@link Keyframe.interpolation} exactly.
   * <p>
   * All four of Blockbench's, bezier included. Collapsing bezier to linear was
   * the tempting simplification and it silently rewrites every eased key an
   * author placed, which is most of what separates a clip that reads as
   * animation from one that reads as interpolation.
   */
  const STRATA_INTERPOLATIONS = { step: 0, linear: 1, catmullrom: 2, bezier: 3 };

  /**
   * Written as a channel's interpolation when its keys do not agree on one.
   * <p>
   * The per-channel byte is a hint and nothing more — the authority is the byte
   * on each key, because that is where Blockbench stores it and a channel may
   * legitimately mix a stepped hold into an eased curve. The hint exists so a
   * sampler can skip per-key branching on the overwhelmingly common uniform
   * channel.
   */
  const STRATA_INTERPOLATION_MIXED = 255;

  /** Set on a keyframe that carries a second, differing outgoing value. */
  const STRATA_KEY_FLAG_HAS_POST = 1;

  /**
   * Version 2's easing bits, kept only so the reader can step over them.
   * <p>
   * Nothing writes them: Blockbench has no per-keyframe easing, so no clip was ever
   * exported carrying one. A version 2 file that somehow did would otherwise have those
   * bytes read as the next keyframe, which corrupts a channel silently.
   */
  const STRATA_KEY_FLAG_LEGACY_EASING = 2;
  const STRATA_KEY_FLAG_LEGACY_EASING_ARG = 4;

  let codec, format, animCodec;

  let modelExportAction, modelImportAction, animExportAction, animImportAction,
      armaturePhysicsAction;
  let propCodec, propFormat;
  let propExportAction, propImportAction;
  let propSettingsAction, materialExportAction, bundleExportAction;

  const _Cube        = typeof ElementCube    !== 'undefined' ? ElementCube    : Cube;
  const _Mesh        = typeof ElementMesh    !== 'undefined' ? ElementMesh    : Mesh;
  const _MeshFace    = typeof ElementMeshFace !== 'undefined' ? ElementMeshFace : MeshFace;
  const _isBB5       = Blockbench.isNewerThan('4.99');

  /**
   * BB5 introduced a dedicated {@link Armature} outliner node that acts as the
   * skeleton root, and {@link ArmatureBone} for individual bones.  Both are
   * undefined in BB ≤ 4.x, so we guard every access behind these constants.
   */
  const _ArmatureCls     = _isBB5 && typeof Armature     !== 'undefined' ? Armature     : null;
  const _ArmatureBoneCls = _isBB5 && typeof ArmatureBone !== 'undefined' ? ArmatureBone : null;

  // ===============================================================
  // BINARY WRITER
  // ===============================================================

  class BinaryWriter {
    constructor() {
      this.buffers = [];
      this.length  = 0;
    }

    writeUInt8(value) {
      const buf = new Uint8Array(1);
      buf[0] = value;
      this.buffers.push(buf);
      this.length += 1;
    }

    writeInt16(value) {
      const ab = new ArrayBuffer(2);
      new DataView(ab).setInt16(0, value, true);
      this.buffers.push(new Uint8Array(ab));
      this.length += 2;
    }

    writeUInt16(value) {
      const ab = new ArrayBuffer(2);
      new DataView(ab).setUint16(0, value, true);
      this.buffers.push(new Uint8Array(ab));
      this.length += 2;
    }

    writeUInt32(value) {
      const ab = new ArrayBuffer(4);
      new DataView(ab).setUint32(0, value, true);
      this.buffers.push(new Uint8Array(ab));
      this.length += 4;
    }

    writeFloat32(value) {
      const ab = new ArrayBuffer(4);
      new DataView(ab).setFloat32(0, value, true);
      this.buffers.push(new Uint8Array(ab));
      this.length += 4;
    }

    writeVector3(vec) {
      this.writeFloat32(vec[0]);
      this.writeFloat32(vec[1]);
      this.writeFloat32(vec[2]);
    }

    // Write a length-prefixed UTF-8 string.
    writeString(str) {
      const bytes = new TextEncoder().encode(str);
      this.writeUInt16(bytes.length);
      this.buffers.push(bytes);
      this.length += bytes.length;
    }

    // Write a fixed-width ASCII field (used for the 4-byte magic number).
    writeFixedString(str, length) {
      const bytes = new TextEncoder().encode(str);
      const buf = new Uint8Array(length);
      buf.set(bytes.slice(0, length));
      this.buffers.push(buf);
      this.length += length;
    }

    toBuffer() {
      const result = new Uint8Array(this.length);
      let offset = 0;
      for (const buf of this.buffers) {
        result.set(buf, offset);
        offset += buf.length;
      }
      return result;
    }
  }

  // ===============================================================
  // BINARY READER
  // ===============================================================

  class BinaryReader {
    constructor(buffer) {
      this.buffer = buffer;
      this.view   = new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength);
      this.offset = 0;
    }

    readUInt8()  { const v = this.buffer[this.offset]; this.offset += 1; return v; }
    readInt16()  { const v = this.view.getInt16(this.offset, true);  this.offset += 2; return v; }
    readUInt16() { const v = this.view.getUint16(this.offset, true); this.offset += 2; return v; }
    readUInt32() { const v = this.view.getUint32(this.offset, true); this.offset += 4; return v; }
    readFloat32(){ const v = this.view.getFloat32(this.offset, true); this.offset += 4; return v; }

    readVector3() {
      return [this.readFloat32(), this.readFloat32(), this.readFloat32()];
    }

    readString() {
      const length = this.readUInt16();
      const bytes  = this.buffer.slice(this.offset, this.offset + length);
      this.offset += length;
      return new TextDecoder().decode(bytes);
    }

    readFixedString(length) {
      const bytes = this.buffer.slice(this.offset, this.offset + length);
      this.offset += length;
      let end = 0;
      while (end < bytes.length && bytes[end] !== 0) end++;
      return new TextDecoder().decode(bytes.slice(0, end));
    }
  }

  // ===============================================================
  // HELPER FUNCTIONS
  // ===============================================================

  function calculateModelBoundingBox() {
    let minX = Infinity, minY = Infinity, minZ = Infinity;
    let maxX = -Infinity, maxY = -Infinity, maxZ = -Infinity;

    for (const cube of Cube.all) {
      if (!cube.visibility) continue;
      const [x1, y1, z1] = cube.from;
      const [x2, y2, z2] = cube.to;
      const inf = cube.inflate || 0;
      for (const [cx, cy, cz] of [
        [x1 - inf, y1 - inf, z1 - inf], [x2 + inf, y1 - inf, z1 - inf],
        [x1 - inf, y2 + inf, z1 - inf], [x2 + inf, y2 + inf, z1 - inf],
        [x1 - inf, y1 - inf, z2 + inf], [x2 + inf, y1 - inf, z2 + inf],
        [x1 - inf, y2 + inf, z2 + inf], [x2 + inf, y2 + inf, z2 + inf]
      ]) {
        minX = Math.min(minX, cx); minY = Math.min(minY, cy); minZ = Math.min(minZ, cz);
        maxX = Math.max(maxX, cx); maxY = Math.max(maxY, cy); maxZ = Math.max(maxZ, cz);
      }
    }

    for (const mesh of Mesh.all) {
      if (!mesh.visibility) continue;
      const mo = mesh.origin || [0, 0, 0];
      for (const key in mesh.vertices) {
        const v = mesh.vertices[key];
        const wx = v[0] + mo[0], wy = v[1] + mo[1], wz = v[2] + mo[2];
        minX = Math.min(minX, wx); minY = Math.min(minY, wy); minZ = Math.min(minZ, wz);
        maxX = Math.max(maxX, wx); maxY = Math.max(maxY, wy); maxZ = Math.max(maxZ, wz);
      }
    }

    if (minX === Infinity) return { min: [0, 0, 0], max: [0, 0, 0] };
    return { min: [minX, minY, minZ], max: [maxX, maxY, maxZ] };
  }

  /**
   * The UV space a texture's coordinates are expressed in, which is not the same
   * thing as its pixel size.
   * <p>
   * Blockbench stores face UVs against a UV grid rather than against image pixels,
   * so a 1024x1024 image may be authored on a 512x512 grid — two image pixels to
   * the UV unit. Exporting only the pixel size leaves the engine dividing by the
   * wrong number and sampling a fraction of the atlas, with no way to tell from the
   * file that anything is wrong.
   *
   * <p>Per texture first, because the grid is a per-texture property in the formats
   * that support it; then the project's grid; then the pixel size, which is the
   * right answer for the many models where the two coincide.
   *
   * @param {object} texture   - The Blockbench {@link Texture}.
   * @param {string} dimension - Either {@code 'width'} or {@code 'height'}.
   * @returns {number} The UV extent along that axis.
   */
  function uvSizeOf(texture, dimension) {
    const perTexture = texture['uv_' + dimension];
    if (typeof perTexture === 'number' && perTexture > 0) return perTexture;

    if (typeof Project !== 'undefined' && Project) {
      const perProject = Project['texture_' + dimension];
      if (typeof perProject === 'number' && perProject > 0) return perProject;
    }
    return texture[dimension] || 16;
  }

  function getTextureNameFromFace(face) {
    if (face && face.texture !== null) {
      const tex = Texture.all.find(t => t.uuid === face.texture);
      if (tex) return tex.name;
    }
    return null;
  }

  function getElementTexture(element) {
    let foundTexture = null;
    const textures = new Set();

    if (element.faces) {
      const isCube = element.faces.north !== undefined;
      if (isCube) {
        for (const faceName of ['north', 'south', 'east', 'west', 'up', 'down']) {
          const name = getTextureNameFromFace(element.faces[faceName]);
          if (name) { textures.add(name); if (!foundTexture) foundTexture = name; }
        }
      } else {
        for (const faceKey in element.faces) {
          const face = element.faces[faceKey];
          if (face.texture != null) {
            const tex = Texture.all.find(t => t.uuid === face.texture);
            if (tex) { textures.add(tex.name); if (!foundTexture) foundTexture = tex.name; }
          }
        }
      }
    }

    if (textures.size > 1) {
      console.warn(`[StrataToolKit] Element "${element.name}" has multiple textures, using: ${foundTexture}`);
    }

    return foundTexture || 'untextured';
  }

  // Reconstruct a Blockbench element (Mesh or Cube) from parsed import data.
  function createBlockbenchElement(meshData, parent, meshKey, textureMap) {
    if (meshData.type === 'blockbench_cuboid') {
      const cube = new _Cube({
        name:     meshData.name || meshKey || 'imported_cube',
        origin:   meshData.origin,
        from:     meshData.from,
        to:       meshData.to,
        rotation: meshData.rotation || [0, 0, 0],
        inflate:  meshData.inflate || 0,
        autouv:   0
      });
      if (meshData.hidden) cube.visibility = false;

      let texUuid = null;
      if (meshData.texture && textureMap.has(meshData.texture)) {
        texUuid = textureMap.get(meshData.texture).uuid;
      }

      for (const key in cube.faces) {
        if (meshData.faces && meshData.faces[key]) {
          const sf = meshData.faces[key];
          cube.faces[key].extend({ uv: sf.uv, texture: texUuid, rotation: sf.rotation || 0 });
        } else {
          cube.faces[key].texture = null;
        }
      }

      cube.init();
      cube.addTo(parent);
      return cube;
    }

    // ---- Free-form Mesh ----
    const mesh = new _Mesh({
      name:     meshData.name || meshKey || 'imported_mesh',
      vertices: {},
      faces:    {},
      rotation: meshData.rotation || [0, 0, 0]
    });

    if (_isBB5 && meshData.shade_smooth) mesh.shading = 'smooth';
    if (meshData.hidden) mesh.visibility = false;
    if (meshData.origin) mesh.origin = meshData.origin;

    for (const key in meshData.vertices) mesh.vertices[key] = meshData.vertices[key];

    for (const faceKey in meshData.faces) {
      const faceData = meshData.faces[faceKey];
      const face = new _MeshFace(mesh, faceData);
      if (meshData.texture && textureMap.has(meshData.texture)) {
        face.texture = textureMap.get(meshData.texture).uuid;
      }
      mesh.faces[faceKey] = face;
    }

    mesh.init();
    mesh.addTo(parent);
    return mesh;
  }

  // ===============================================================
  // ARMATURE HELPERS (BB5 Only)
  // ===============================================================

  /**
   * Reads the project's table of simulated armatures.
   * <p>
   * Keyed by armature name rather than by UUID: a name is what the file carries and what
   * survives a model being exported, re-imported and exported again. A UUID survives none
   * of that.
   *
   * @returns {Object<string,boolean>} Armature name to whether it is simulated.
   */
  function physicsArmatureTable() {
    const stored = getProjectVar('physics_armatures', null);
    return (stored && typeof stored === 'object') ? stored : {};
  }

  /**
   * Whether one armature is simulated rather than animation-driven.
   *
   * @param {object} armature - The armature.
   * @returns {boolean} True when the solver drives it.
   */
  function isPhysicsArmature(armature) {
    const name = armature.name || '';
    const table = physicsArmatureTable();
    if (typeof table[name] === 'boolean') return table[name];

    /*
     * Nothing said, so the old convention answers: a rig whose bones were named ph_ was
     * a physics rig, and every such rig in the wild is a whole armature.
     */
    const bones = typeof armature.getAllBones === 'function' ? armature.getAllBones() : [];
    return bones.some(bone => (bone.name || '').startsWith(STRATA_PHYSICS_PREFIX));
  }

  /**
   * Records whether an armature is simulated.
   *
   * @param {string}  armatureName - The armature's name.
   * @param {boolean} physics      - Whether the solver drives it.
   */
  function setPhysicsArmature(armatureName, physics) {
    const table = { ...physicsArmatureTable() };
    table[armatureName] = physics;
    setProjectVar('physics_armatures', table);
  }

  /**
   * The dialog an author tags armatures in.
   * <p>
   * One dialog listing every armature rather than a property on the selection: which
   * armatures the solver drives is a decision about the rig as a whole, and seeing them
   * together is how somebody notices the one they forgot.
   */
  function showArmaturePhysicsDialog() {
    const armatures = _ArmatureCls ? (_ArmatureCls.all || []) : [];
    if (armatures.length === 0) {
      Blockbench.showMessageBox({
        title:   'No Armatures',
        message: 'This project has no armatures. An armature deforms a mesh across a '
          + 'joint, and tagging one as physics says the solver drives it rather than '
          + 'the animation - so there is nothing to tag until one exists.',
        icon:    'info'
      });
      return;
    }

    const form = {};
    armatures.forEach((armature, index) => {
      form['armature_' + index] = {
        label:       armature.name || 'armature',
        type:        'checkbox',
        value:       isPhysicsArmature(armature),
        description: 'Simulated: the solver drives these bones and animation keys on '
          + 'them are ignored'
      };
    });

    new Dialog({
      id:    'strata_physics_armatures',
      title: 'Strata Physics Armatures',
      form,
      onConfirm(data) {
        armatures.forEach((armature, index) => {
          setPhysicsArmature(armature.name || 'armature', !!data['armature_' + index]);
        });
        this.hide();
        Blockbench.showQuickMessage(`Tagged ${armatures.length} armature(s)`, 1500);
      }
    }).show();
  }

  /**
   * Builds an ordered flat list of ArmatureBone instances for an Armature via
   * {@link Armature#getAllBones}, then constructs a UUID-to-local-index lookup.
   * <p>
   * The flat order produced by getAllBones() is stable and must be used
   * consistently across both export and import so that local bone indices
   * serialised into the skin data remain valid on round-trip.
   *
   * @param {Armature} armature - The BB5 armature instance.
   * @returns {{ bones: ArmatureBone[], indexMap: Map<string,number> }}
   */
  function buildBoneIndex(armature) {
    const bones    = armature.getAllBones();
    const indexMap = new Map();
    bones.forEach((b, i) => indexMap.set(b.uuid, i));
    return { bones, indexMap };
  }

  /**
   * Collects per-vertex skinning influences for a single Mesh that belongs to
   * the given Armature.  The result is a parallel array aligned with the
   * {@code vertexKeyOrder} array — one entry per vertex, each entry being an
   * array of up to four {@code {localBoneIndex, weight}} pairs sorted by
   * descending weight and then normalised so they sum to 1.
   * <p>
   * Physics-flagged bones (name prefixed with {@code ph_}) typically produce a
   * single-weight influence of 1.0 per vertex; the normalisation step handles
   * blended weights for smooth-skinned regions as well.
   *
   * @param {Mesh}             mesh          - The skinned Mesh element.
   * @param {ArmatureBone[]}   boneList      - Ordered flat bone list.
   * @param {Map<string,number>} boneIndexMap - UUID → local-index map.
   * @param {string[]}         vertexKeyOrder - Vertex keys in export order.
   * @returns {Array<Array<{localBoneIndex:number, weight:number}>>}
   */
  function collectSkinData(mesh, boneList, vertexKeyOrder) {
    return vertexKeyOrder.map(vkey => {
      const influences = [];
      for (let bi = 0; bi < boneList.length; bi++) {
        const w = boneList[bi].getVertexWeight(mesh, vkey);
        if (w > 0.001) influences.push({ localBoneIndex: bi, weight: w });
      }
      // Sort by weight descending and cap at 4 (standard GPU skinning limit).
      influences.sort((a, b) => b.weight - a.weight);
      const capped = influences.slice(0, 4);
      // Normalise so influences always sum to 1.0.
      const total  = capped.reduce((s, inf) => s + inf.weight, 0);
      if (total > 0) capped.forEach(inf => { inf.weight /= total; });
      return capped;
    });
  }

  // ===============================================================
  // BASE64 HELPERS — legacy container only
  // ===============================================================

  /**
   * Decodes a base64 string back to a Uint8Array.
   * <p>
   * Retained for one reason: {@code .strentity} files exported before the
   * format became plain binary wrap their payload in a JSON envelope with the
   * bytes base64-encoded inside. Reading one still has to decode it. Nothing
   * writes that envelope any more, so there is no encoder to match this.
   *
   * @param {string} b64 - Base64-encoded string.
   * @returns {Uint8Array} Decoded binary data.
   */
  function base64ToUint8Array(b64) {
    const binary = atob(b64);
    const out    = new Uint8Array(binary.length);
    for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
    return out;
  }

  /**
   * Reports whether a byte buffer opens with the ASCII {@code STRM} magic.
   * <p>
   * This is the one test that separates a real {@code .strentity} from a legacy
   * JSON envelope, which opens with {@code &#123;}. Checked on the bytes rather than by
   * decoding to text first, because decoding megabytes of geometry as UTF-8 to
   * look at four characters is work done to answer a question four bytes already
   * answer.
   *
   * @param {Uint8Array} bytes - Buffer to inspect.
   * @returns {boolean} {@code true} when the buffer is raw STRM binary.
   */
  function hasStrmMagic(bytes) {
    return bytes.length >= 4
      && bytes[0] === 0x53 && bytes[1] === 0x54
      && bytes[2] === 0x52 && bytes[3] === 0x4D;
  }

  /**
   * Unwraps a legacy JSON-enveloped {@code .strentity} into its raw bytes.
   * <p>
   * Fails with the file's name rather than a bare JSON syntax error, because the
   * realistic way to arrive here is a file that is neither shape — a truncated
   * download, or something renamed to {@code .strentity} that never was one — and
   * "Unexpected token < in JSON" names none of that.
   *
   * @param {string} text - The file content, decoded as UTF-8.
   * @param {string} path - Source path, for diagnostics.
   * @returns {Uint8Array} The decoded STRM payload.
   */
  function decodeLegacyEnvelope(text, path) {
    let envelope;
    try {
      envelope = JSON.parse(text);
    } catch (err) {
      throw new Error(
        `[StrataToolKit] - Error - "${path}" is neither raw STRM binary nor a legacy `
        + `JSON envelope; it may be truncated or not a Strata model at all (${err.message})`
      );
    }
    if (!envelope || typeof envelope.binary !== 'string') {
      throw new Error(
        `[StrataToolKit] - Error - "${path}" parsed as JSON but carries no "binary" `
        + 'payload; a legacy .strentity envelope must hold the base64 model in that key'
      );
    }
    return base64ToUint8Array(envelope.binary);
  }

  // ===============================================================
  // CODEC IMPLEMENTATION
  // ===============================================================

  class StrataCodec extends Codec {
    constructor() {
      /**
       * BB's Codec constructor signature is (id: string, options: object).
       *
       * load_filter is the property BB reads to:
       *   1. Build the extension list in File > Open / Ctrl+O
       *   2. Match an opened file's extension to this codec — without it BB
       *      falls through to "File format not supported" even when the plugin
       *      is loaded.
       *   3. Decide how to read the file before handing it to parse().
       *
       * {@code type} is that third thing, and it takes one of BB's read types:
       * 'json', 'text' or 'binary'. It previously held the display name, which
       * is not a read type at all, so BB fell back to its JSON path and ran
       * autoParseJSON over the file. That is the entire reason the model used to
       * be wrapped in a JSON envelope with the geometry base64'd inside it —
       * a container built to satisfy a mis-set field, costing a third more bytes
       * and a decode at both ends. Declaring 'binary' lets the model be what it
       * always was.
       */
      super('strentity', {
        name:        'Strata Entity Model',
        extension:   'strentity',
        remember:    false,
        load_filter: {
          extensions: ['strentity', 'strmodel'],
          type:       'binary'
        }
      });
    }

    // ===============================================================
    // compile() — Export from Blockbench to binary .strentity
    //
    // Binary layout (v3.0):
    //   [HEADER 64 bytes]
    //   [STRING TABLE]
    //   [TEXTURES]
    //   [GROUP BONES]       ← legacy Bedrock-style Group hierarchy
    //   [MESHES]            ← regular + skinned; skinned carry armatureIndex + skin data
    //   [CUBOIDS]
    //   [ARMATURES]         ← NEW in v3.0; ArmatureBone skeleton + per-bone metadata
    // ===============================================================
    compile(options = {}) {
      const writer      = new BinaryWriter();
      const stringTable = [];
      const stringMap   = new Map();

      function addString(str) {
        if (!stringMap.has(str)) { stringMap.set(str, stringTable.length); stringTable.push(str); }
        return stringMap.get(str);
      }

      addString(options.modelId || 'strata:model');

      /*
       * No skin identifier is written. Entity materials live outside the binary in a
       * companion .strskin, and which one a model wears is resolved by the engine from
       * the model's own identifier — so the geometry says nothing about it, and a model
       * can be renamed, or given a different skin, without being re-exported.
       */

      // ---- Textures -----------------------------------------------------------
      /**
       * Texture records are named by their skin key so the table lines up with
       * the companion {@code .strskin}. {@code textureIndexMap} stays keyed by
       * the Blockbench texture name because {@link getElementTexture} resolves
       * faces to that name.
       */
      const textureData     = [];
      const textureIndexMap = new Map();
      const skinKeys        = buildSkinTextureKeyIndex();

      Texture.all.forEach(tex => {
        const idx = addString(skinKeys.get(tex.uuid) || tex.name);
        textureIndexMap.set(tex.name, textureData.length);
        textureData.push({
          nameIndex: idx,
          width:  tex.width  || 16,
          height: tex.height || 16,
          uvWidth:  uvSizeOf(tex, 'width'),
          uvHeight: uvSizeOf(tex, 'height')
        });
      });

      // ---- Armature pre-pass --------------------------------------------------
      /**
       * We must identify every ArmatureBone's UUID before processing meshes so
       * that the skin data can reference local bone indices.  We also determine
       * which Mesh elements are owned by an Armature here, so that the Group
       * bone walk below can skip them.
       */
      const armatureDataList  = [];
      const meshArmatureIndex = new Map(); // Mesh UUID -> armatureDataList index

      if (_ArmatureCls) {
        for (const armature of (_ArmatureCls.all || [])) {
          const armIdx = armatureDataList.length;

          // Tag every Mesh that is a direct child of this armature.
          for (const child of armature.children) {
            if (child instanceof _Mesh) meshArmatureIndex.set(child.uuid, armIdx);
          }

          // Build flat bone list and record rest-pose data.
          const { bones: allBones } = buildBoneIndex(armature);
          const armBoneRecords = [];

          /** Walk the bone tree to capture parent-index relationships. */
          function recordArmBone(bone, parentLocalIndex) {
            const localIndex = armBoneRecords.length;
            /*
             * Bit 0 is visibility, and that is all a bone says now. Bit 1 was a per-bone
             * physics flag, set for a bone named ph_; whether the solver drives these
             * bones is the armature's statement, not each bone's, so it is written there
             * and nowhere else.
             */
            const boneFlags = bone.visibility === false ? 1 : 0;

            armBoneRecords.push({
              nameIndex:   addString(bone.name || 'bone'),
              parentIndex: parentLocalIndex,
              head:        Array.isArray(bone.origin)   ? bone.origin.slice()   : [0, 0, 0],
              rotation:    Array.isArray(bone.rotation) ? bone.rotation.slice() : [0, 0, 0],
              length:      typeof bone.length === 'number' ? bone.length : 8,
              boneFlags
            });

            for (const child of (bone.children || [])) {
              if (_ArmatureBoneCls && child instanceof _ArmatureBoneCls) {
                recordArmBone(child, localIndex);
              }
            }
          }

          for (const child of armature.children) {
            if (_ArmatureBoneCls && child instanceof _ArmatureBoneCls) {
              recordArmBone(child, -1);
            }
          }

          armatureDataList.push({
            nameIndex: addString(armature.name || 'Armature'),
            origin:    Array.isArray(armature.origin) ? armature.origin.slice() : [0, 0, 0],
            physics:   isPhysicsArmature(armature),
            bones:     armBoneRecords,
            /** Keep a reference for skin data collection below. */
            _bbRef:    armature
          });
        }
      }

      // ---- Group-bone hierarchy (existing Bedrock-style) ----------------------
      const boneData    = [];
      const meshData    = [];
      const cuboidData  = [];
      const boneIdxMap  = new Map();
      const seenMeshIds = new Set();

      function processBone(bone, parentIndex) {
        const boneIndex = boneData.length;
        boneIdxMap.set(bone.uuid, boneIndex);
        const nameIndex = addString(bone.name);
        const elements  = [];

        for (const child of bone.children) {
          if (child instanceof _Cube) {
            const cuboidIndex = cuboidData.length;
            const uniqueKey   = `${bone.name}_cuboid_${cuboidIndex}`;
            const texture     = getElementTexture(child);
            const texIdx      = textureIndexMap.get(texture) || 0;
            const faceIds     = { north: 0, south: 1, east: 2, west: 3, up: 4, down: 5 };
            const faces       = [];

            for (const faceName of ['north', 'south', 'east', 'west', 'up', 'down']) {
              const face = child.faces[faceName];
              if (face && face.texture !== null) {
                faces.push({ id: faceIds[faceName], uv: face.uv || [0, 0, 16, 16], rotation: face.rotation || 0 });
              }
            }

            cuboidData.push({
              nameIndex: addString(uniqueKey), texIdx,
              origin: child.origin || [0, 0, 0], rotation: child.rotation || [0, 0, 0],
              from: child.from, to: child.to, inflate: child.inflate || 0,
              hidden: !child.visibility, faces
            });
            elements.push({ type: 1, index: cuboidIndex });

          } else if (child instanceof _Mesh) {
            // Meshes owned by an Armature are handled in the skinned-mesh pass below.
            if (meshArmatureIndex.has(child.uuid)) continue;

            const meshIndex = meshData.length;
            const uniqueKey = `${bone.name}_mesh_${meshIndex}`;
            const texture   = getElementTexture(child);
            const texIdx    = textureIndexMap.get(texture) || 0;
            const vertices  = [];
            const vertMap   = new Map();
            let vi = 0;

            for (const vkey in child.vertices) {
              vertMap.set(vkey, vi++);
              vertices.push(child.vertices[vkey]);
            }

            const faces = [];
            for (const fkey in child.faces) {
              const face     = child.faces[fkey];
              const faceVerts = face.vertices.map(vk => ({
                vertexIndex: vertMap.get(vk),
                uv: face.uv[vk] || [0, 0]
              }));
              faces.push({ vertices: faceVerts });
            }

            meshData.push({
              nameIndex: addString(uniqueKey), texIdx,
              origin: child.origin || [0, 0, 0], rotation: child.rotation || [0, 0, 0],
              hidden: !child.visibility, smooth: child.shading === 'smooth',
              armatureIndex: -1, skinData: null,
              vertices, faces
            });
            elements.push({ type: 0, index: meshIndex });
            seenMeshIds.add(child.uuid);
          }
        }

        boneData.push({
          nameIndex, parentIndex,
          pivot:    bone.origin || [0, 0, 0],
          rotation: (bone.rotation && (bone.rotation[0] || bone.rotation[1] || bone.rotation[2]))
            ? bone.rotation.slice() : [0, 0, 0],
          hidden:   !bone.visibility,
          elements
        });

        for (const child of bone.children) {
          if (child instanceof Group) processBone(child, boneIndex);
        }
      }

      const rootGroupBones = Outliner.root.filter(e => e instanceof Group);
      if (rootGroupBones.length > 0) processBone(rootGroupBones[0], -1);

      // ---- Armature -> Group-bone parent resolution ---------------------------
      /**
       * boneIdxMap is now fully populated.  Walk every armature and resolve its
       * parent: if the armature sits inside a Group bone in the outliner (e.g.
       * a hair armature parented to the head bone), record the corresponding
       * boneData index so the engine can re-attach it on load.
       * -1 means the armature is a top-level outliner root.
       */
      if (_ArmatureCls) {
        for (const armRec of armatureDataList) {
          const parentGroup = armRec._bbRef.parent;
          armRec.parentGroupBoneIndex =
            (parentGroup instanceof Group && boneIdxMap.has(parentGroup.uuid))
              ? boneIdxMap.get(parentGroup.uuid)
              : -1;
        }
      }

      // ---- Skinned mesh collection --------------------------------------------
      if (_ArmatureCls) {
        for (let armIdx = 0; armIdx < armatureDataList.length; armIdx++) {
          const armRec     = armatureDataList[armIdx];
          const armature   = armRec._bbRef;
          const { bones: allBones, indexMap } = buildBoneIndex(armature);

          for (const child of armature.children) {
            if (!(child instanceof _Mesh)) continue;
            if (seenMeshIds.has(child.uuid))  continue;
            seenMeshIds.add(child.uuid);

            const meshIndex     = meshData.length;
            const texture       = getElementTexture(child);
            const texIdx        = textureIndexMap.get(texture) || 0;
            const vertexKeyOrder = Object.keys(child.vertices);
            const vertices      = vertexKeyOrder.map(k => child.vertices[k]);
            const vertMap       = new Map(vertexKeyOrder.map((k, i) => [k, i]));

            const faces = [];
            for (const fkey in child.faces) {
              const face      = child.faces[fkey];
              const faceVerts = face.vertices.map(vk => ({
                vertexIndex: vertMap.get(vk),
                uv: face.uv[vk] || [0, 0]
              }));
              faces.push({ vertices: faceVerts });
            }

            const skinData = collectSkinData(child, allBones, vertexKeyOrder);

            meshData.push({
              nameIndex: addString(child.name || `skinned_mesh_${meshIndex}`),
              texIdx, armatureIndex: armIdx,
              origin: child.origin || [0, 0, 0], rotation: child.rotation || [0, 0, 0],
              hidden: !child.visibility, smooth: child.shading === 'smooth',
              skinData, vertices, faces
            });
          }
        }
      }

      // ---- String table byte size ---------------------------------------------
      let stringTableSize = 0;
      const enc = new TextEncoder();
      for (const s of stringTable) stringTableSize += 2 + enc.encode(s).length;

      // ---- Bounding box -------------------------------------------------------
      const bbox = calculateModelBoundingBox();

      // ===============================================================
      // Write binary
      // ===============================================================

      // -- Header (64 bytes total) ----------------------------------------------
      /**
       * Header evolution:
       * <ul>
       *   <li>v3.0 — bytes 18-19 changed from the first two reserved bytes to
       *       armatureCount; bytes 20-23 hold stringTableSize (uint32); bytes
       *       48-63 are the remaining 16 reserved bytes (18 in v2.0).</li>
       *   <li>v4.0 — bytes 48-49 became skinIndex, a string-table index naming
       *       the companion {@code .strskin}. Bytes 50-63 stay reserved, so the
       *       header remains 64 bytes wide in every version.</li>
       *   <li>v5.0 — skinIndex is gone and bytes 48-63 are all reserved again.
       *       A model no longer names its materials at all.</li>
       * </ul>
       * The {@code STRM} magic is deliberately unchanged: only the container's
       * file extension was renamed to {@code .strentity}, and keeping the magic
       * lets previously exported files load untouched.
       */
      writer.writeFixedString('STRM', 4);
      writer.writeUInt16(STRATA_BINARY_VERSION);
      writer.writeUInt16(0);                       // flags
      writer.writeUInt16(stringTable.length);
      writer.writeUInt16(textureData.length);
      writer.writeUInt16(boneData.length);
      writer.writeUInt16(meshData.length);
      writer.writeUInt16(cuboidData.length);
      writer.writeUInt16(armatureDataList.length); // ← NEW: was first 2 reserved bytes in v2.0
      writer.writeUInt32(stringTableSize);
      writer.writeVector3(bbox.min);
      writer.writeVector3(bbox.max);
      /* v5.0 gave v4.0's skinIndex back to the reserved block; the header stays 64 bytes. */
      for (let i = 0; i < 16; i++) writer.writeUInt8(0);

      // -- String table ---------------------------------------------------------
      for (const s of stringTable) writer.writeString(s);

      // -- Textures -------------------------------------------------------------
      /*
       * v5.1 appends the UV grid size. The pixel size stays because the skin file
       * reports it too and the two disagreeing is worth noticing, but it is the UV
       * size that face coordinates are measured against.
       */
      for (const tex of textureData) {
        writer.writeUInt16(tex.nameIndex);
        writer.writeUInt16(tex.width);
        writer.writeUInt16(tex.height);
        writer.writeUInt16(tex.uvWidth);
        writer.writeUInt16(tex.uvHeight);
      }

      // -- Group bones ----------------------------------------------------------
      for (const bone of boneData) {
        writer.writeUInt16(bone.nameIndex);
        writer.writeInt16(bone.parentIndex);
        writer.writeVector3(bone.pivot);
        writer.writeVector3(bone.rotation);
        writer.writeUInt8(bone.hidden ? 1 : 0);
        writer.writeUInt16(bone.elements.length);
        for (const elem of bone.elements) {
          writer.writeUInt8(elem.type);
          writer.writeUInt16(elem.index);
        }
      }

      // -- Meshes ---------------------------------------------------------------
      /**
       * v3.0 mesh record vs v2.0:
       *   After the flags byte, a new int16 armatureIndex field is inserted.
       *   -1 means a regular (non-skinned) mesh.
       *   Flag bit 2 (0x04) is set when armatureIndex ≥ 0 to signal the
       *   presence of per-vertex skin data after the face records.
       */
      for (const mesh of meshData) {
        const isSkinned = mesh.armatureIndex >= 0;
        const flags     = (mesh.hidden ? 1 : 0) | (mesh.smooth ? 2 : 0) | (isSkinned ? 4 : 0);

        writer.writeUInt16(mesh.nameIndex);
        writer.writeUInt16(mesh.texIdx);
        writer.writeVector3(mesh.origin);
        writer.writeVector3(mesh.rotation);
        writer.writeUInt8(flags);
        writer.writeInt16(mesh.armatureIndex); // NEW field in v3.0
        writer.writeUInt32(mesh.vertices.length);
        writer.writeUInt32(mesh.faces.length);

        for (const v of mesh.vertices) writer.writeVector3(v);

        for (const face of mesh.faces) {
          writer.writeUInt8(face.vertices.length);
          for (const fv of face.vertices) {
            writer.writeUInt32(fv.vertexIndex);
            writer.writeFloat32(fv.uv[0]);
            writer.writeFloat32(fv.uv[1]);
          }
        }

        // Per-vertex skin data immediately follows face data when skinned.
        if (isSkinned && mesh.skinData) {
          for (const vertInfluences of mesh.skinData) {
            const count = Math.min(vertInfluences.length, 4);
            writer.writeUInt8(count);
            for (let k = 0; k < count; k++) {
              writer.writeUInt16(vertInfluences[k].localBoneIndex);
              writer.writeFloat32(vertInfluences[k].weight);
            }
          }
        }
      }

      // -- Cuboids --------------------------------------------------------------
      for (const cub of cuboidData) {
        writer.writeUInt16(cub.nameIndex);
        writer.writeUInt16(cub.texIdx);
        writer.writeVector3(cub.origin);
        writer.writeVector3(cub.rotation);
        writer.writeVector3(cub.from);
        writer.writeVector3(cub.to);
        writer.writeFloat32(cub.inflate);
        writer.writeUInt8(cub.hidden ? 1 : 0);
        writer.writeUInt8(cub.faces.length);
        for (const face of cub.faces) {
          writer.writeUInt8(face.id);
          writer.writeFloat32(face.uv[0]);
          writer.writeFloat32(face.uv[1]);
          writer.writeFloat32(face.uv[2]);
          writer.writeFloat32(face.uv[3]);
          writer.writeUInt8(face.rotation);
        }
      }

      // -- Armatures (v3.0+, parentGroupBoneIndex added in v3.1) ---------------
      /**
       * Each armature record (v3.1 layout):
       *   uint16   nameIndex
       *   float32x3 origin
       *   int16    parentGroupBoneIndex  (-1 = outliner root, else Group bone idx)
       *   uint8    armatureFlags         (bit 0 = physics; new in v511)
       *   uint16   boneCount
       *   For each bone:
       *     uint16   nameIndex
       *     int16    parentIndex  (-1 = root bone inside armature)
       *     float32x3 head (origin / pivot)
       *     float32x3 rotation   (rest-pose Euler angles, degrees)
       *     float32  length
       *     uint8    boneFlags   (bit 0 = hidden; bit 1 was a per-bone physics flag
       *                            before v511, and is neither written nor read now)
       */
      for (const arm of armatureDataList) {
        writer.writeUInt16(arm.nameIndex);
        writer.writeVector3(arm.origin);
        writer.writeInt16(arm.parentGroupBoneIndex); // -1 = root; new in v3.1
        writer.writeUInt8(arm.physics ? STRATA_ARMATURE_FLAG_PHYSICS : 0);
        writer.writeUInt16(arm.bones.length);
        for (const b of arm.bones) {
          writer.writeUInt16(b.nameIndex);
          writer.writeInt16(b.parentIndex);
          writer.writeVector3(b.head);
          writer.writeVector3(b.rotation);
          writer.writeFloat32(b.length);
          writer.writeUInt8(b.boneFlags);
        }
      }

      /**
       * The raw STRM binary, and nothing around it.
       * <p>
       * This used to be wrapped in a JSON envelope with the bytes base64-encoded
       * inside, because the codec declared no read type and Blockbench's open
       * path therefore ran JSON.parse over the file. The envelope cost a third
       * more bytes on disk, an encode on every export and a decode on every
       * import, and it made a binary format lie about being text to every other
       * tool that looked at it. The codec now declares {@code type: 'binary'},
       * so none of that is needed.
       *
       * <p>The bytes themselves are unchanged, which is why
       * {@link STRATA_BINARY_VERSION} does not move: the container changed, the
       * format did not. Files written before this still load — see parse().
       *
       * @returns {Uint8Array} The complete .strentity payload.
       */
      return writer.toBuffer();
    }

    // ===============================================================
    // parse() — Load a binary .strentity into Blockbench
    // ===============================================================

    /**
     * Rebuilds a Blockbench scene from a {@code .strentity} binary.
     * <p>
     * The caller must have created the target project first — an entity always
     * loads into a project of its own rather than merging into whatever happens
     * to be open, because its skin defines a complete texture set that would
     * collide with an existing one.
     *
     * <p>Backward compatible across every published binary version:
     * <ul>
     *   <li>v2.0 — no armatureCount; stringTableSize sits at byte 18; mesh
     *       records have no armatureIndex field.</li>
     *   <li>v3.0 — inserts armatureCount (uint16) at byte 18, moving
     *       stringTableSize to byte 20, and adds an int16 armatureIndex after
     *       each mesh's flags byte. The header stays 64 bytes.</li>
     *   <li>v3.1 — adds parentGroupBoneIndex (int16) to each armature record.</li>
     *   <li>v4.0 — adds skinIndex (uint16) at byte 48.</li>
     *   <li>v5.0 — removes it again; the engine resolves a skin from the model id.</li>
     *   <li>v5.1 — texture records gain the UV grid size, which is not the pixel size.</li>
     * </ul>
     *
     * @param {*}      buffer  - Binary, JSON-wrapped or pre-parsed file content.
     * @param {string} path    - Source path, used for diagnostics only.
     * @param {{skin:?object}} [options] - Optional parsed {@code .strskin}.
     */
    parse(buffer, path, options = {}) {

      // ---- Input-type resolution -----------------------------------------------
      /**
       * A {@code .strentity} is raw STRM binary. Everything below exists because
       * the file was not always raw, and because Blockbench delivers file content
       * in whichever shape the calling path happens to produce.
       *
       * <p>Shapes that arrive here:
       * <ul>
       *   <li>{@code Uint8Array} / {@code ArrayBuffer} — the normal path, from
       *       both the import action and File > Open now that the codec declares
       *       {@code type: 'binary'}.</li>
       *   <li>A JSON object carrying {@code strentity_version} — a legacy
       *       envelope that BB's autoParseJSON already unpacked.</li>
       *   <li>A string — a legacy envelope BB read as text.</li>
       * </ul>
       *
       * <p>The two legacy shapes are read, never written. A file exported before
       * the container changed still opens; every file written from here on is
       * plain binary.
       */
      let resolvedBuffer;

      if (buffer instanceof Uint8Array || buffer instanceof ArrayBuffer) {
        const u8 = buffer instanceof ArrayBuffer ? new Uint8Array(buffer) : buffer;
        resolvedBuffer = hasStrmMagic(u8) ? u8 : decodeLegacyEnvelope(
          new TextDecoder().decode(u8), path
        );
      } else if (buffer && typeof buffer === 'object'
                 && (buffer.strentity_version || buffer.strmodel_version)) {
        resolvedBuffer = base64ToUint8Array(buffer.binary);
      } else if (typeof buffer === 'string') {
        resolvedBuffer = decodeLegacyEnvelope(buffer, path);
      } else {
        throw new Error(
          '[StrataToolKit] - Error - Unrecognised input type passed to parse() '
          + `for "${path}"; expected binary file content`
        );
      }

      const reader = new BinaryReader(resolvedBuffer);

      // -- Header ---------------------------------------------------------------
      const magic = reader.readFixedString(4);
      if (magic !== 'STRM') throw new Error('Invalid Strata model: magic number mismatch');

      const version      = reader.readUInt16();
      const _flags       = reader.readUInt16();
      const stringCount  = reader.readUInt16();
      const textureCount = reader.readUInt16();
      const boneCount    = reader.readUInt16();
      const meshCount    = reader.readUInt16();
      const cuboidCount  = reader.readUInt16();

      let armatureCount = 0;
      if (version >= 300) {
        armatureCount = reader.readUInt16(); // position 18 in v3.0
      }
      // In v2.0 the uint16 at position 18 was the first two bytes of reserved;
      // no explicit read needed — the parser falls through to stringTableSize.

      const stringTableSize = reader.readUInt32();
      const bboxMin         = reader.readVector3();
      const bboxMax         = reader.readVector3();

      /**
       * v4.0 spends the first two reserved bytes on skinIndex, the string-table
       * index of the companion {@code .strskin}. Older files have no skin
       * reference and leave those bytes zeroed.
       */
      let skinIndex = -1;
      if (version >= 400 && version < 500) skinIndex = reader.readUInt16();

      // Reserved tail: 16 in v5.0, 14 in v4.0, 16 in v3.0, 18 in v2.0.
      const reservedCount = version >= 500 ? 16
        : (version >= 400 ? 14 : (version >= 300 ? 16 : 18));
      for (let i = 0; i < reservedCount; i++) reader.readUInt8();

      // -- String table ---------------------------------------------------------
      const stringTable = [];
      for (let i = 0; i < stringCount; i++) stringTable.push(reader.readString());

      // -- Textures -------------------------------------------------------------
      /**
       * Texture records are named by their skin key, so a {@code .strskin}
       * applied afterwards via {@link applyImportedSkin} can find each one by
       * name and supply its authoritative dimensions and material grouping.
       */
      const textures   = [];
      const textureMap = new Map();

      for (let i = 0; i < textureCount; i++) {
        const nameIndex = reader.readUInt16();
        const width     = reader.readUInt16();
        const height    = reader.readUInt16();
        /* Before v5.1 the UV grid was not recorded, and the pixel size stood in for it. */
        const uvWidth   = version >= 510 ? reader.readUInt16() : width;
        const uvHeight  = version >= 510 ? reader.readUInt16() : height;
        const texName   = stringTable[nameIndex];

        const texture = new Texture({ name: texName, width, height }).add(false);
        /*
         * Restore the grid the UVs were authored against, or a re-export would write
         * back the pixel size and quietly halve every coordinate.
         */
        if (typeof texture.uv_width === 'number') {
          texture.uv_width  = uvWidth;
          texture.uv_height = uvHeight;
        }
        if (i === 0 && typeof Project !== 'undefined' && Project) {
          Project.texture_width  = uvWidth;
          Project.texture_height = uvHeight;
        }

        textureMap.set(texName, texture);
        textures.push({ name: texName, texture });
      }

      // -- Group bones ----------------------------------------------------------
      const groupBones    = [];
      const groupBoneElems = [];

      for (let i = 0; i < boneCount; i++) {
        const nameIndex    = reader.readUInt16();
        const parentIndex  = reader.readInt16();
        const pivot        = reader.readVector3();
        const rotation     = reader.readVector3();
        const boneFlags    = reader.readUInt8();
        const elementCount = reader.readUInt16();
        const elements     = [];
        for (let j = 0; j < elementCount; j++) {
          elements.push({ type: reader.readUInt8(), index: reader.readUInt16() });
        }
        groupBones.push({ name: stringTable[nameIndex], parentIndex, pivot, rotation, hidden: (boneFlags & 1) !== 0 });
        groupBoneElems.push(elements);
      }

      // -- Meshes ---------------------------------------------------------------
      const meshes = [];

      for (let i = 0; i < meshCount; i++) {
        const nameIndex    = reader.readUInt16();
        const textureIndex = reader.readUInt16();
        const origin       = reader.readVector3();
        const rotation     = reader.readVector3();
        const meshFlags    = reader.readUInt8();

        // armatureIndex field only exists in v3.0.
        let armatureIndex = -1;
        if (version >= 300) armatureIndex = reader.readInt16();

        const isSkinned   = (meshFlags & 4) !== 0;
        const vertexCount = reader.readUInt32();
        const faceCount   = reader.readUInt32();

        const vertices    = {};
        const vertexKeys  = [];
        for (let j = 0; j < vertexCount; j++) {
          const pos = reader.readVector3();
          const key = `v${j}`;
          vertices[key] = pos;
          vertexKeys.push(key);
        }

        const faces = {};
        for (let j = 0; j < faceCount; j++) {
          const faceVertCount = reader.readUInt8();
          const faceVerts     = [];
          const faceUVs       = {};
          for (let k = 0; k < faceVertCount; k++) {
            const vIdx  = reader.readUInt32();
            const u     = reader.readFloat32();
            const v     = reader.readFloat32();
            const vKey  = vertexKeys[vIdx];
            faceVerts.push(vKey);
            faceUVs[vKey] = [u, v];
          }
          faces[`f${j}`] = { vertices: faceVerts, uv: faceUVs };
        }

        // Per-vertex skin data follows face data in v3.0 skinned meshes.
        const skinData = [];
        if (isSkinned && version >= 300) {
          for (let j = 0; j < vertexCount; j++) {
            const influenceCount = reader.readUInt8();
            const influences     = [];
            for (let k = 0; k < influenceCount; k++) {
              influences.push({ localBoneIndex: reader.readUInt16(), weight: reader.readFloat32() });
            }
            skinData.push(influences);
          }
        }

        meshes.push({
          type:        'blockbench_mesh',
          name:        stringTable[nameIndex],
          texture:     textures[textureIndex]?.name || 'untextured',
          origin, rotation,
          hidden:      (meshFlags & 1) !== 0,
          shade_smooth:(meshFlags & 2) !== 0,
          skinned:     isSkinned,
          armatureIndex,
          skinData,
          vertices, faces, vertexKeys
        });
      }

      // -- Cuboids --------------------------------------------------------------
      const cuboids   = [];
      const faceNames = ['north', 'south', 'east', 'west', 'up', 'down'];

      for (let i = 0; i < cuboidCount; i++) {
        const nameIndex  = reader.readUInt16();
        const texIndex   = reader.readUInt16();
        const origin     = reader.readVector3();
        const rotation   = reader.readVector3();
        const from       = reader.readVector3();
        const to         = reader.readVector3();
        const inflate    = reader.readFloat32();
        const cubFlags   = reader.readUInt8();
        const faceCount  = reader.readUInt8();
        const faces      = {};

        for (let j = 0; j < faceCount; j++) {
          const faceId   = reader.readUInt8();
          const u1       = reader.readFloat32();
          const v1       = reader.readFloat32();
          const u2       = reader.readFloat32();
          const v2       = reader.readFloat32();
          const rot      = reader.readUInt8();
          faces[faceNames[faceId]] = { uv: [u1, v1, u2, v2], rotation: rot };
        }

        cuboids.push({
          type: 'blockbench_cuboid',
          name: stringTable[nameIndex], texture: textures[texIndex]?.name || 'untextured',
          origin, rotation, from, to, inflate,
          hidden: (cubFlags & 1) !== 0, faces
        });
      }

      // -- Armatures (v3.0+) ----------------------------------------------------
      const armatureDefs = [];

      for (let i = 0; i < armatureCount; i++) {
        const nameIndex = reader.readUInt16();
        const origin    = reader.readVector3();
        /**
         * parentGroupBoneIndex was added in v3.1.  For v3.0 files every armature
         * is treated as a root-level node (index -1).
         */
        const parentGroupBoneIndex = version >= 301 ? reader.readInt16() : -1;

        /* The armature flags byte arrived at 511; before it, the bones spoke instead. */
        const armFlags = version >= STRATA_VERSION_WITH_ARMATURE_FLAGS
          ? reader.readUInt8()
          : 0;
        let physics = (armFlags & STRATA_ARMATURE_FLAG_PHYSICS) !== 0;

        const bCount    = reader.readUInt16();
        const bones     = [];

        for (let j = 0; j < bCount; j++) {
          const bNameIndex = reader.readUInt16();
          const parentIdx  = reader.readInt16();
          const head       = reader.readVector3();
          const rotation   = reader.readVector3();
          const length     = reader.readFloat32();
          const bFlags     = reader.readUInt8();

          /*
           * In a file older than 511, bit 1 was a per-bone physics flag written for a
           * bone named ph_. One bone carrying it simulates the armature it belongs to,
           * which is what those rigs meant: a ph_ chain was always a whole armature.
           */
          if (version < STRATA_VERSION_WITH_ARMATURE_FLAGS && (bFlags & 2) !== 0) {
            physics = true;
          }

          bones.push({
            name:            stringTable[bNameIndex],
            parentIndex:     parentIdx,
            head, rotation, length,
            hidden:          (bFlags & 1) !== 0
          });
        }

        armatureDefs.push({
          name: stringTable[nameIndex], origin, parentGroupBoneIndex, physics, bones
        });
      }

      // ===============================================================
      // Rebuild Blockbench scene
      // ===============================================================

      // 1. Group-bone hierarchy -------------------------------------------------
      /**
       * In BB5, Group.mesh (the underlying THREE.Object3D) is only created by
       * an explicit init() call.  Without it, Canvas.updateAll() → updateTransform()
       * reaches "parent.mesh.add(child.mesh)" and throws because parent.mesh is
       * undefined.  We init() every group first so the THREE.js scene graph is
       * fully wired before any addTo() or element-placement happens.
       */
      const boneGroups = groupBones.map(b => {
        const g = new Group({ name: b.name, origin: b.pivot, rotation: b.rotation });
        if (b.hidden) g.visibility = false;
        g.init(); // creates g.mesh and registers the node
        return g;
      });

      for (let i = 0; i < groupBones.length; i++) {
        const b = groupBones[i];
        if (b.parentIndex >= 0 && b.parentIndex < boneGroups.length) {
          boneGroups[i].addTo(boneGroups[b.parentIndex]);
        } else {
          boneGroups[i].addTo(); // no argument = add to Outliner.root
        }
      }

      for (let i = 0; i < groupBoneElems.length; i++) {
        const parent = boneGroups[i];
        for (const elem of groupBoneElems[i]) {
          if (elem.type === 0) {
            const md = meshes[elem.index];
            if (!md.skinned) createBlockbenchElement(md, parent, md.name, textureMap);
          } else {
            const cd = cuboids[elem.index];
            createBlockbenchElement(cd, parent, cd.name, textureMap);
          }
        }
      }

      // 2. Armature + ArmatureBone hierarchy (BB5 only) -------------------------

      /**
       * Warn on older Blockbench versions when the file contains armature data
       * that cannot be reconstructed without the BB5 Armature/ArmatureBone API.
       * Non-armature elements (Group bones, cuboids, regular meshes) are still
       * imported normally.
       */
      if (armatureDefs.length > 0 && (!_ArmatureCls || !_ArmatureBoneCls)) {
        Blockbench.showMessageBox({
          title:   'Partial Import',
          message: `This model contains ${armatureDefs.length} armature(s) with skinned mesh data that require Blockbench 5 or later. The armature skeleton and skinned meshes have been skipped; all other elements were imported successfully.`,
          icon:    'warning'
        });
      }

      if (_ArmatureCls && _ArmatureBoneCls && armatureDefs.length > 0) {
        for (let armIdx = 0; armIdx < armatureDefs.length; armIdx++) {
          const armDef   = armatureDefs[armIdx];

          /**
           * Node creation order matters for BB5 outliner integrity:
           *   1. Create + init the Armature and immediately addTo the outliner.
           *   2. Create all ArmatureBone instances (flat), init + addTo each in
           *      pre-order (parents are guaranteed lower indices than children
           *      because recordArmBone uses a pre-order DFS walk on export).
           *   3. Create each skinned Mesh, init + addTo the armature.
           *   4. Restore vertex weights via setVertexWeight after the mesh is
           *      fully initialised and parented.
           */

          // Step 1 — Armature node
          const armature = new _ArmatureCls({ name: armDef.name, origin: armDef.origin });
          armature.init();
          /**
           * Attach the armature to its parent Group bone (e.g. head bone for hair)
           * when parentGroupBoneIndex is valid, otherwise place it at the root.
           * boneGroups is already fully built and init()ed at this point.
           */
          const armParent = armDef.parentGroupBoneIndex >= 0
            && armDef.parentGroupBoneIndex < boneGroups.length
            ? boneGroups[armDef.parentGroupBoneIndex]
            : undefined;
          armParent ? armature.addTo(armParent) : armature.addTo();

          // Step 2 — Flat bone array; pre-order index guarantees parent < child.
          const builtBones = armDef.bones.map(bDef => {
            const bone = new _ArmatureBoneCls({
              name:     bDef.name,
              origin:   bDef.head,
              rotation: bDef.rotation,
              length:   bDef.length
            });
            /**
             * Explicit length assignment guards against BB constructors that do
             * not forward unknown keys to the instance.
             */
            bone.length = bDef.length;
            if (bDef.hidden) bone.visibility = false;
            return bone;
          });

          /*
           * The tag comes back with the armature. Without this a model exported, closed
           * and re-opened would export again with every armature animation-driven, which
           * is the quiet kind of loss that is only noticed in the game.
           */
          setPhysicsArmature(armDef.name, armDef.physics);

          for (let bi = 0; bi < armDef.bones.length; bi++) {
            const bDef  = armDef.bones[bi];
            const parent = bDef.parentIndex >= 0 && bDef.parentIndex < builtBones.length
              ? builtBones[bDef.parentIndex]
              : armature;
            builtBones[bi].init();
            builtBones[bi].addTo(parent);
          }

          // Step 3 — Skinned mesh reconstruction
          for (const md of meshes) {
            if (!md.skinned || md.armatureIndex !== armIdx) continue;

            const mesh = new _Mesh({
              name:     md.name,
              vertices: {},
              faces:    {},
              rotation: md.rotation || [0, 0, 0]
            });

            if (_isBB5 && md.shade_smooth) mesh.shading = 'smooth';
            if (md.hidden) mesh.visibility = false;
            if (md.origin) mesh.origin = md.origin;

            for (const key in md.vertices) mesh.vertices[key] = md.vertices[key];

            for (const faceKey in md.faces) {
              const faceData = md.faces[faceKey];
              const face     = new _MeshFace(mesh, faceData);
              if (md.texture && textureMap.has(md.texture)) {
                face.texture = textureMap.get(md.texture).uuid;
              }
              mesh.faces[faceKey] = face;
            }

            mesh.init();
            mesh.addTo(armature);

            // Step 4 — Vertex weight restoration
            /**
             * setVertexWeight is called after mesh.init() and mesh.addTo() so
             * the mesh is fully registered before any bone references it.
             * A bounds check on localBoneIndex guards against mismatched files.
             */
            if (md.skinData && md.skinData.length > 0) {
              for (let vi = 0; vi < md.vertexKeys.length; vi++) {
                const vkey       = md.vertexKeys[vi];
                const influences = md.skinData[vi] || [];
                for (const inf of influences) {
                  if (inf.localBoneIndex < 0 || inf.localBoneIndex >= builtBones.length) continue;
                  builtBones[inf.localBoneIndex].setVertexWeight(mesh, vkey, inf.weight);
                }
              }
            }
          }
        }
      }

      Canvas.updateAll();
    }

    // ===============================================================
    // load() — Called by Blockbench when a .strentity is opened via File > Open
    // or the home-screen "Open Model" button.  Always creates a fresh project;
    // the merge path is handled exclusively by the import action.
    // ===============================================================
    load(data, file) {
      newProject(format);
      /**
       * {@code data} is passed through untouched rather than coerced here.
       * <p>
       * With {@code load_filter.type: 'binary'} this is normally a Uint8Array,
       * but a legacy envelope opened from a stale file association can still
       * arrive as a parsed JSON object or a string. parse() resolves all three,
       * and doing it there keeps one resolver rather than two that can disagree.
       * Coercing here is also what previously broke: {@code new Uint8Array(obj)}
       * on a JSON object yields a zero-length array, and parse() threw on an
       * empty buffer.
       */
      this.parse(data, file.path);
      Canvas.updateAll();
    }
  }

  // ===============================================================
  // SKELETON FINGERPRINT
  // ===============================================================

  /**
   * Collects every bone name in the order the engine will index them.
   * <p>
   * <b>This traversal must match {@code compile()} exactly.</b> The engine builds
   * its skeleton from the records {@code compile()} writes — group bones first,
   * depth-first from the single root, then each armature's bones depth-first —
   * and the fingerprint is only worth anything if both sides enumerate the same
   * sequence. The two walks are deliberately written the same shape below:
   * {@code processBone} and {@code recordArmBone} are what this mirrors.
   *
   * @returns {string[]} Bone names, group bones then armature bones.
   */
  function collectSkeletonBoneNames() {
    const names = [];

    function walkGroup(bone) {
      names.push(bone.name);
      for (const child of bone.children) {
        if (child instanceof Group) walkGroup(child);
      }
    }

    const rootGroupBones = Outliner.root.filter(e => e instanceof Group);
    if (rootGroupBones.length > 0) walkGroup(rootGroupBones[0]);

    if (_ArmatureCls) {
      for (const armature of (_ArmatureCls.all || [])) {
        function walkArmBone(bone) {
          names.push(bone.name || 'bone');
          for (const child of (bone.children || [])) {
            if (_ArmatureBoneCls && child instanceof _ArmatureBoneCls) walkArmBone(child);
          }
        }
        for (const child of armature.children) {
          if (_ArmatureBoneCls && child instanceof _ArmatureBoneCls) walkArmBone(child);
        }
      }
    }

    return names;
  }

  /**
   * Hashes the ordered bone names of the current model into a uint32.
   * <p>
   * FNV-1a, chosen because it is four lines in both JavaScript and Java and
   * neither language has to import anything to agree with the other. A hash the
   * two sides computed differently would refuse every clip ever exported, which
   * is a worse failure than the one the fingerprint exists to prevent.
   *
   * <p>Names are NUL-separated so that a rig of {@code ["arm", "rest"]} cannot
   * collide with one of {@code ["armrest"]}.
   *
   * @param {string[]} names - Bone names in engine order.
   * @returns {number} The fingerprint, as an unsigned 32-bit integer.
   */
  function hashBoneNames(names) {
    let hash = 0x811c9dc5;
    const encoder = new TextEncoder();
    for (const name of names) {
      for (const byte of encoder.encode(name)) {
        hash = Math.imul(hash ^ byte, 0x01000193);
      }
      hash = Math.imul(hash ^ 0, 0x01000193);
    }
    return hash >>> 0;
  }

  // ===============================================================
  // ANIMATION CODEC (.stranim)
  // ===============================================================

  /**
   * Resolves the outliner node an animator drives, and which hierarchy it is in.
   * <p>
   * BB5 keys every animator by its node's UUID and offers {@code OutlinerNode.uuids}
   * to resolve it, which is a firmer answer than the animator's own {@code type}
   * string: a {@link BoneAnimator} drives a {@link Group} and an
   * {@link ArmatureBoneAnimator} drives an {@link ArmatureBone}, and the class of
   * the node is what the engine's two bone kinds actually correspond to.
   *
   * @param {string} uuid - The animator's UUID.
   * @returns {{name: string, kind: number}|null} The target, or null when the
   *   animator drives something that is not a bone — a cube, a mesh, a null
   *   object, or the effects track.
   */
  function resolveAnimationTarget(uuid) {
    const node = typeof OutlinerNode !== 'undefined' ? OutlinerNode.uuids[uuid] : null;
    if (!node) return null;
    if (node instanceof Group) {
      return { name: node.name, kind: STRATA_TARGET_KINDS.group };
    }
    if (_ArmatureBoneCls && node instanceof _ArmatureBoneCls) {
      return { name: node.name || 'bone', kind: STRATA_TARGET_KINDS.armature };
    }
    return null;
  }

  /**
   * Reads one keyframe into the flat record the writer emits.
   * <p>
   * Values come through {@link Keyframe#calc}, not {@link Keyframe#get}: a data
   * point holds a Molang expression, and {@code calc} is what evaluates it to the
   * number the timeline is actually showing. A keyframe holding a literal costs
   * the same either way; one holding {@code 'math.sin(query.anim_time * 90)'}
   * would otherwise be written as the string {@code NaN}.
   *
   * <p>Two data points mean a discontinuity: {@code data_points[0]} is the value
   * approached from the left and {@code data_points[1]} the value leaving to the
   * right, which is how an instant pop is authored without splitting the channel.
   * The second is written only when it differs, because on every other keyframe
   * in every clip it would be three floats restating the first.
   *
   * @param {Keyframe} kf - The keyframe.
   * @returns {object} A flat record for the writer.
   */
  function readKeyframe(kf) {
    const value = [kf.calc('x', 0), kf.calc('y', 0), kf.calc('z', 0)];

    let post = null;
    if (kf.data_points.length > 1) {
      const outgoing = [kf.calc('x', 1), kf.calc('y', 1), kf.calc('z', 1)];
      if (outgoing.some((v, i) => v !== value[i])) post = outgoing;
    }

    const interpolation = STRATA_INTERPOLATIONS[kf.interpolation] ?? STRATA_INTERPOLATIONS.linear;

    const flags = post ? STRATA_KEY_FLAG_HAS_POST : 0;

    const record = {
      time: kf.time,
      interpolation,
      flags,
      value,
      post,
      bezier: null
    };

    /*
     * Bezier handles are per axis: bezier_left_time and its three siblings are
     * three-component vectors, one entry each for X, Y and Z. That is what makes
     * a rotation channel three independent scalar curves rather than a sequence
     * of orientations, and it is the reason the engine interpolates component-wise
     * instead of converting any of this to quaternions.
     */
    if (interpolation === STRATA_INTERPOLATIONS.bezier) {
      const handle = vec => Array.isArray(vec) ? [vec[0] || 0, vec[1] || 0, vec[2] || 0] : [0, 0, 0];
      record.bezier = {
        leftTime:   handle(kf.bezier_left_time),
        leftValue:  handle(kf.bezier_left_value),
        rightTime:  handle(kf.bezier_right_time),
        rightValue: handle(kf.bezier_right_value)
      };
    }

    return record;
  }

  /**
   * Gathers every transform channel of one animation into flat records.
   *
   * @param {Animation} animation - The animation to read.
   * @param {function(string):number} addString - String table interner.
   * @returns {{channels: object[], duration: number, skipped: string[]}}
   */
  function readAnimationChannels(animation, addString) {
    const channels = [];
    const skipped = [];
    let latestKey = 0;

    for (const uuid in animation.animators) {
      const animator = animation.animators[uuid];
      if (!animator || !animator.channels) continue;

      const target = resolveAnimationTarget(uuid);
      if (!target) {
        /*
         * An effects track, or an animator driving a cube or a mesh directly. Neither
         * is a bone, and the engine's pose stack has nowhere to put one. Named in the
         * export summary rather than dropped in silence, because an author who keyed a
         * cube is owed the information that nothing will play it.
         */
        if (animator.name) skipped.push(animator.name);
        continue;
      }

      for (const channelName in animator.channels) {
        const property = STRATA_PROPERTIES[channelName];
        if (property === undefined) continue;

        const keyframes = animator[channelName];
        if (!keyframes || keyframes.length === 0) continue;

        /*
         * Sorted on the way out. Blockbench keeps keyframes in the order they were
         * created, and the engine's sampler walks a cursor forward on the assumption
         * that time only increases along the array — an unsorted channel would make it
         * step backwards through a curve it thought it was advancing along.
         */
        const keys = keyframes
          .map(readKeyframe)
          .sort((a, b) => a.time - b.time);

        latestKey = Math.max(latestKey, keys[keys.length - 1].time);

        const modes = new Set(keys.map(k => k.interpolation));
        channels.push({
          targetNameIndex: addString(target.name),
          targetKind:      target.kind,
          property,
          interpolation:   modes.size === 1 ? keys[0].interpolation : STRATA_INTERPOLATION_MIXED,
          keys
        });
      }
    }

    /*
     * Blockbench's animation length is authoritative, but it is a field an author can
     * leave at zero while keying past it. A clip whose declared duration falls short
     * of its own last keyframe would be cut off mid-motion, so the longer of the two
     * wins and the file records a duration that can actually contain the animation.
     */
    return { channels, skipped, duration: Math.max(animation.length || 0, latestKey) };
  }

  /**
   * Compiles animations into a {@code .stranim} binary.
   * <p>
   * Layout, little-endian throughout, sharing the string-table convention of
   * {@code .strentity} so the engine's reader can share its cursor:
   *
   * <pre>
   *   [HEADER 32 bytes]
   *     magic 'STAN' (4) | version u16 | flags u16
   *     string count u16 | string table size u32
   *     clip count u16 | skeleton fingerprint u32 | reserved (12)
   *   [STRING TABLE]
   *   [CLIPS]
   *     nameIndex u16 | duration f32 | loopMode u8 | channelCount u16 | eventCount u16
   *     [CHANNELS]
   *       targetNameIndex u16 | targetKind u8 | property u8 | interpolation u8 | keyCount u16
   *       [KEYS] time f32 | interpolation u8 | keyFlags u8 | value 3xf32
   *              [if flags &amp; 1] post 3xf32
   *              [if bezier]     leftTime 3xf32 | leftValue 3xf32
   *                              rightTime 3xf32 | rightValue 3xf32
   *     [EVENTS] time f32 | kindIndex u16 | payloadIndex u16 | authority u8
   * </pre>
   *
   * <h3>Events are reserved, not written</h3>
   *
   * Every clip declares an event count of zero in this version. The section's
   * <em>layout</em> is settled now because inserting one into a published format
   * later is expensive; its <em>meaning</em> waits for §9, which is what defines
   * what an authority byte holds. Writing markers out under a guessed authority
   * value would bake that guess into every file exported before §9 landed.
   *
   * @param {Animation[]} animations - The animations to compile.
   * @returns {Uint8Array} The file contents.
   */
  function compileAnimationFile(animations) {
    const writer      = new BinaryWriter();
    const stringTable = [];
    const stringMap   = new Map();

    function addString(str) {
      if (!stringMap.has(str)) { stringMap.set(str, stringTable.length); stringTable.push(str); }
      return stringMap.get(str);
    }

    const clips   = [];
    const skipped = new Set();

    for (const animation of animations) {
      if (!(animation instanceof Animation)) continue;

      const read = readAnimationChannels(animation, addString);
      read.skipped.forEach(name => skipped.add(name));

      if (read.channels.length === 0) {
        console.warn(`[StrataToolKit] - Skipped - Animation "${animation.name}" `
          + 'has no bone channels and was not written');
        continue;
      }

      clips.push({
        nameIndex: addString(animation.name || 'clip'),
        duration:  read.duration,
        loopMode:  STRATA_LOOP_MODES[animation.loop] ?? STRATA_LOOP_MODES.once,
        channels:  read.channels
      });
    }

    if (clips.length === 0) {
      throw new Error('No animations with bone channels were found. A .stranim with no '
        + 'clips would be a file the engine loads and cannot play anything from.');
    }

    const fingerprint = hashBoneNames(collectSkeletonBoneNames());

    let stringTableSize = 0;
    const enc = new TextEncoder();
    for (const s of stringTable) stringTableSize += 2 + enc.encode(s).length;

    // -- Header (32 bytes total) ----------------------------------------------
    writer.writeFixedString('STAN', 4);
    writer.writeUInt16(STRATA_ANIM_VERSION);
    writer.writeUInt16(0);                 // flags
    writer.writeUInt16(stringTable.length);
    writer.writeUInt32(stringTableSize);
    writer.writeUInt16(clips.length);
    writer.writeUInt32(fingerprint);
    for (let i = 0; i < 12; i++) writer.writeUInt8(0);

    // -- String table ---------------------------------------------------------
    for (const s of stringTable) writer.writeString(s);

    // -- Clips ----------------------------------------------------------------
    for (const clip of clips) {
      writer.writeUInt16(clip.nameIndex);
      writer.writeFloat32(clip.duration);
      writer.writeUInt8(clip.loopMode);
      writer.writeUInt16(clip.channels.length);
      writer.writeUInt16(0);               // event count; see the note above

      for (const channel of clip.channels) {
        writer.writeUInt16(channel.targetNameIndex);
        writer.writeUInt8(channel.targetKind);
        writer.writeUInt8(channel.property);
        writer.writeUInt8(channel.interpolation);
        writer.writeUInt16(channel.keys.length);

        for (const key of channel.keys) {
          writer.writeFloat32(key.time);
          writer.writeUInt8(key.interpolation);
          writer.writeUInt8(key.flags);
          writer.writeVector3(key.value);
          if (key.post) writer.writeVector3(key.post);
          if (key.bezier) {
            writer.writeVector3(key.bezier.leftTime);
            writer.writeVector3(key.bezier.leftValue);
            writer.writeVector3(key.bezier.rightTime);
            writer.writeVector3(key.bezier.rightValue);
          }
        }
      }
    }

    if (skipped.size > 0) {
      Blockbench.showMessageBox({
        title:   'Animation Exported With Omissions',
        message: `${clips.length} clip(s) were written, but these animators do not drive a `
          + `bone and were left out:\n\n${[...skipped].join(', ')}\n\n`
          + 'The engine poses a skeleton, so only Group bones and Armature bones can be '
          + 'animated. Keys on a cube or mesh have nowhere to play.',
        icon:    'warning'
      });
    }

    console.log(`[StrataToolKit] - Exported - ${clips.length} clip(s), `
      + `fingerprint 0x${fingerprint.toString(16).padStart(8, '0')}`);

    return writer.toBuffer();
  }

  /**
   * Reads a {@code .stranim} back into flat clip records.
   * <p>
   * The same walk as {@link compileAnimationFile}, backwards, and it has to stay that
   * way: every optional field in a keyframe is announced by a flag rather than by its
   * presence, so a reader that guessed wrong about one would not fail — it would read the
   * next field's bytes as this one's and produce a clip full of plausible nonsense.
   *
   * @param {Uint8Array} buffer - The file's bytes.
   * @returns {{version:number, fingerprint:number, clips:object[]}}
   */
  function parseAnimationFile(buffer) {
    const reader = new BinaryReader(buffer);

    const magic = reader.readFixedString(4);
    if (magic !== 'STAN') {
      throw new Error(`This is not a Strata animation file: it begins "${magic}" rather `
        + 'than "STAN". A .strentity holds the model, not its clips.');
    }

    const version = reader.readUInt16();
    if (version > STRATA_ANIM_VERSION) {
      throw new Error(`This .stranim is version ${version} and this plugin reads up to `
        + `${STRATA_ANIM_VERSION}. Update the toolkit rather than importing it partially.`);
    }

    reader.readUInt16();                       // flags; none are defined
    const stringCount = reader.readUInt16();
    reader.readUInt32();                       // string table size, in bytes
    const clipCount   = reader.readUInt16();
    const fingerprint = reader.readUInt32();
    for (let i = 0; i < 12; i++) reader.readUInt8();

    const strings = [];
    for (let i = 0; i < stringCount; i++) strings.push(reader.readString());

    const clips = [];
    for (let c = 0; c < clipCount; c++) {
      const name         = strings[reader.readUInt16()];
      const duration     = reader.readFloat32();
      const loopMode     = reader.readUInt8();
      const channelCount = reader.readUInt16();
      const eventCount   = reader.readUInt16();

      const channels = [];
      for (let ch = 0; ch < channelCount; ch++) {
        const targetName = strings[reader.readUInt16()];
        const targetKind = reader.readUInt8();
        const property   = reader.readUInt8();
        reader.readUInt8();                    // the channel's shared mode; a hint only
        const keyCount   = reader.readUInt16();

        const keys = [];
        for (let k = 0; k < keyCount; k++) keys.push(readKeyRecord(reader, version));
        channels.push({ targetName, targetKind, property, keys });
      }

      /*
       * Nothing writes events yet, but the count is read and the records skipped rather
       * than assumed absent: a file from a build that does write them must not silently
       * import as though its clips ended early.
       */
      for (let e = 0; e < eventCount; e++) {
        reader.readFloat32(); reader.readUInt16(); reader.readUInt16(); reader.readUInt8();
      }

      clips.push({ name, duration, loopMode, channels });
    }

    return { version, fingerprint, clips };
  }

  /**
   * Reads one keyframe, honouring the flags that say which optional fields follow.
   *
   * @param {BinaryReader} reader  - Positioned at the keyframe.
   * @param {number}       version - The file's format version.
   * @returns {object} A flat keyframe record.
   */
  function readKeyRecord(reader, version) {
    const time          = reader.readFloat32();
    const interpolation = reader.readUInt8();
    const flags         = reader.readUInt8();
    const value         = reader.readVector3();

    const post = (flags & STRATA_KEY_FLAG_HAS_POST) ? reader.readVector3() : null;

    /* Version 2 could put an easing here; version 3 removed it. Step over it. */
    if (version === 2 && (flags & STRATA_KEY_FLAG_LEGACY_EASING)) {
      reader.readUInt8();
      if (flags & STRATA_KEY_FLAG_LEGACY_EASING_ARG) reader.readFloat32();
    }

    let bezier = null;
    if (interpolation === STRATA_INTERPOLATIONS.bezier) {
      bezier = {
        leftTime:   reader.readVector3(),
        leftValue:  reader.readVector3(),
        rightTime:  reader.readVector3(),
        rightValue: reader.readVector3()
      };
    }

    return { time, interpolation, value, post, bezier };
  }

  /** The reverse of the tables the writer uses: wire code back to Blockbench's name. */
  function nameForCode(table, code, fallback) {
    return Object.keys(table).find(key => table[key] === code) || fallback;
  }

  /**
   * Finds the outliner node a channel names.
   * <p>
   * {@code targetKind} decides which hierarchy to look in, exactly as it did on the way
   * out. Both hierarchies may hold a bone of the same name, and a channel that searched
   * whichever was indexed first would animate the wrong one on any rig where they do.
   *
   * @param {string} name - The bone's name.
   * @param {number} kind - A value of {@link STRATA_TARGET_KINDS}.
   * @returns {?object} The node, or null when this rig has no such bone.
   */
  function findAnimationTarget(name, kind) {
    if (kind === STRATA_TARGET_KINDS.armature) {
      return allArmatureBones().find(bone => (bone.name || '') === name) || null;
    }
    return (typeof Group !== 'undefined' ? Group.all : []).find(g => g.name === name) || null;
  }

  /**
   * Rebuilds every clip in a {@code .stranim} as a Blockbench animation.
   * <p>
   * Imported into the open project rather than a new one, because a clip has no geometry
   * of its own: it is a set of curves naming bones, and the only project it means anything
   * in is the one holding the rig it was authored against.
   *
   * @param {Uint8Array} buffer - The file's bytes.
   * @returns {boolean} Whether anything was imported.
   */
  function importAnimations(buffer) {
    const file = parseAnimationFile(buffer);

    const rigFingerprint = hashBoneNames(collectSkeletonBoneNames());
    if (file.fingerprint !== rigFingerprint) {
      /*
       * A warning rather than a refusal. The fingerprint is over bone names, so it moves
       * the moment a bone is added or renamed - which is exactly when somebody most wants
       * their old clips back, to fix them.
       */
      Blockbench.showMessageBox({
        title:   'Clips Were Authored Against A Different Rig',
        message: 'This .stranim carries skeleton fingerprint 0x'
          + file.fingerprint.toString(16).padStart(8, '0') + ', and this project\'s rig is '
          + '0x' + rigFingerprint.toString(16).padStart(8, '0') + '. The clips will be '
          + 'imported anyway; channels naming a bone this rig does not have are listed '
          + 'when the import finishes.',
        icon:    'warning'
      });
    }

    const missing = new Set();
    let imported = 0;

    for (const clip of file.clips) {
      const animation = new Animation({
        name:   clip.name,
        loop:   nameForCode(STRATA_LOOP_MODES, clip.loopMode, 'once'),
        length: clip.duration
      });
      if (typeof animation.add === 'function') animation.add();

      /*
       * Selected before a single keyframe is made, and this is not cosmetic.
       * BoneAnimator.createKeyframe finishes with `Animation.selected.setLength()` - the
       * static, not the animator's own animation - so importing into a project where
       * nothing is selected throws on a null, and importing while some other clip is
       * selected would silently retime that one instead of this.
       */
      if (typeof animation.select === 'function') animation.select();

      for (const channel of clip.channels) {
        const target = findAnimationTarget(channel.targetName, channel.targetKind);
        if (!target) {
          missing.add(channel.targetName);
          continue;
        }

        const animator = animation.getBoneAnimator(target);
        if (!animator) {
          missing.add(channel.targetName);
          continue;
        }

        const channelName = nameForCode(STRATA_PROPERTIES, channel.property, 'rotation');
        for (const key of channel.keys) applyKeyframe(animator, channelName, key);
      }

      /*
       * Restated after the keyframes, because each one grew the length to fit itself.
       * setLength clamps to getMaxLength, so a clip that ends on silence keeps the
       * duration it was authored with and one that does not is left long enough.
       */
      if (typeof animation.setLength === 'function') animation.setLength(clip.duration);

      imported++;
    }

    if (missing.size > 0) {
      Blockbench.showMessageBox({
        title:   'Animation Imported With Omissions',
        message: `${imported} clip(s) were imported. These channels name bones this rig `
          + `does not have, and were left out:\n\n${[...missing].join(', ')}`,
        icon:    'warning'
      });
    }

    Blockbench.showQuickMessage(`Imported ${imported} clip(s)`, 1500);
    return imported > 0;
  }

  /**
   * Puts one keyframe back on a channel.
   * <p>
   * Created first and then written to, rather than constructed in one call: Blockbench's
   * keyframe constructor takes the value and the time, and everything else - the second
   * data point, the interpolation, the four bezier handles - is a property on
   * the keyframe it returns. Setting them afterwards is the one shape that does not depend
   * on which optional arguments this Blockbench version happens to accept.
   *
   * @param {object} animator    - The bone animator.
   * @param {string} channelName - 'rotation', 'position' or 'scale'.
   * @param {object} key         - A record from {@link readKeyRecord}.
   */
  function applyKeyframe(animator, channelName, key) {
    const keyframe = animator.createKeyframe(
      { x: key.value[0], y: key.value[1], z: key.value[2] },
      key.time, channelName, false, false);

    if (!keyframe) return;

    keyframe.interpolation = nameForCode(STRATA_INTERPOLATIONS, key.interpolation, 'linear');

    if (key.post && keyframe.data_points) {
      /* A second data point is how an instant pop is authored without splitting a channel. */
      if (keyframe.data_points.length < 2 && typeof keyframe.getUndoCopy === 'function') {
        keyframe.data_points.push({ ...keyframe.data_points[0] });
      }
      if (keyframe.data_points.length > 1) {
        keyframe.data_points[1].x = key.post[0];
        keyframe.data_points[1].y = key.post[1];
        keyframe.data_points[1].z = key.post[2];
      }
    }

    if (key.bezier) {
      keyframe.bezier_left_time   = key.bezier.leftTime.slice();
      keyframe.bezier_left_value  = key.bezier.leftValue.slice();
      keyframe.bezier_right_time  = key.bezier.rightTime.slice();
      keyframe.bezier_right_value = key.bezier.rightValue.slice();
    }
  }

  /**
   * Writes every animation in the project to a {@code .stranim} beside the model.
   * <p>
   * One file for the whole project rather than one per clip. A clip is bound to a
   * skeleton, every clip here shares that skeleton, and so the fingerprint that
   * proves the binding is one value they can share rather than one repeated per
   * file. It also means an entity's animations arrive together or not at all,
   * which matches how the engine loads them.
   */
  function exportAnimations() {
    try {
      const animations = (typeof Animation !== 'undefined' && Animation.all) || [];
      if (animations.length === 0) {
        Blockbench.showMessageBox({
          title:   'Export Error',
          message: 'This project has no animations. Create one in the Animate tab first.',
          icon:    'error'
        });
        return;
      }

      const context = resolveAssetContext();
      Blockbench.export({
        type:       'Strata Entity Animation',
        extensions: ['stranim'],
        name:       context.id,
        content:    compileAnimationFile(animations),
        /** Binary, for the same reason the model beside it is. */
        savetype:   'binary'
      });
    } catch (err) {
      reportExportFailure('animations', err);
    }
  }

  // ===============================================================
  // Strata Project Variables
  // ===============================================================

  /**
   * The asset kinds a Strata project can be authored as.
   * <p>
   * {@code BLOCK} and {@code PROP} are the two {@code .strprop} flavours; the
   * distinction is purely an authoring-side concern, since both emit the same
   * JSON shape and differ only in the {@code strata_type} marker and in the
   * asset sub-folder generated identifiers are routed through.
   * {@code ENTITY} belongs to the binary {@code .strentity} format and is never
   * user-selectable — it is implied by the active {@link ModelFormat}.
   */
  const STRATA_ASSET_KINDS = {
    BLOCK:  'block',
    PROP:   'prop',
    ENTITY: 'entity'
  };

  /** Asset-kind → sub-folder used inside {@code textures/} and {@code materials/}. */
  const ASSET_KIND_FOLDERS = {
    [STRATA_ASSET_KINDS.BLOCK]:  'blocks',
    [STRATA_ASSET_KINDS.PROP]:   'props',
    [STRATA_ASSET_KINDS.ENTITY]: 'entities'
  };

  /** Namespace applied when neither the project nor the plugin setting supplies one. */
  const FALLBACK_NAMESPACE = 'strata';

  /** Plugin-wide default namespace setting; created during {@code onload}. */
  let namespaceSetting;

  /**
   * Reads the plugin-wide default namespace.
   * <p>
   * Falls back to {@link FALLBACK_NAMESPACE} when the setting has not been
   * registered yet (for instance while the plugin is still loading) so that no
   * caller ever has to handle an undefined namespace.
   *
   * @returns {string} The configured default namespace.
   */
  function defaultNamespace() {
    const value = namespaceSetting ? namespaceSetting.value : null;
    return sanitiseIdentifierSegment(value) || FALLBACK_NAMESPACE;
  }

  /**
   * Reads a Strata authoring variable off the active project.
   * <p>
   * Variables live directly on the {@link ModelProject} instance under a
   * {@code strata_} prefix.  Storing them on the project rather than in module
   * scope keeps every open tab independent, and {@code compile}/{@code parse}
   * round-trip them through the {@code .strprop} file so a re-opened model
   * keeps its namespace and asset kind.
   *
   * @param {string} key      - Variable name without the {@code strata_} prefix.
   * @param {*}      fallback - Value returned when the variable is unset.
   * @returns {*} The stored value, or {@code fallback}.
   */
  function getProjectVar(key, fallback) {
    if (typeof Project === 'undefined' || !Project) return fallback;
    const value = Project['strata_' + key];
    return (value === undefined || value === null || value === '') ? fallback : value;
  }

  /**
   * Writes a Strata authoring variable onto the active project.
   *
   * @param {string} key   - Variable name without the {@code strata_} prefix.
   * @param {*}      value - Value to store.
   */
  function setProjectVar(key, value) {
    if (typeof Project === 'undefined' || !Project) return;
    Project['strata_' + key] = value;
  }

  /**
   * Normalises an arbitrary user string into a single resource-path segment.
   * <p>
   * Strata {@link Identifier}s accept lowercase alphanumerics plus
   * {@code _ - .}; anything else (spaces, capitals, punctuation) is folded to an
   * underscore so a project titled "My Oak Chair" still yields a legal
   * {@code my_oak_chair} path segment.
   *
   * @param {string} raw - The unsanitised input.
   * @returns {string} A legal path segment, or an empty string when nothing survived.
   */
  function sanitiseIdentifierSegment(raw) {
    if (typeof raw !== 'string') return '';
    return raw.trim()
      .toLowerCase()
      .replace(/[^a-z0-9_.-]+/g, '_')
      .replace(/^_+|_+$/g, '');
  }

  /**
   * Determines the asset kind implied by the active {@link ModelFormat}.
   * <p>
   * Entity projects are never asked which kind they are — the binary
   * {@code .strentity} format is the answer. Everything else defaults to a
   * prop until the author says otherwise in the project dialog.
   *
   * @returns {string} One of {@link STRATA_ASSET_KINDS}.
   */
  function defaultKindForFormat() {
    if (typeof Format !== 'undefined' && Format && Format === format) {
      return STRATA_ASSET_KINDS.ENTITY;
    }
    return STRATA_ASSET_KINDS.PROP;
  }

  /**
   * Resolves the full set of identifier variables for the active project.
   * <p>
   * The namespace resolution order is project override → plugin setting →
   * {@link FALLBACK_NAMESPACE}, so a per-project value always wins but neither
   * the setting nor the project is ever required to be present. The asset id
   * falls back to the Blockbench project name, sanitised into a legal path
   * segment.
   *
   * @returns {{namespace:string, kind:string, folder:string, id:string}}
   */
  function resolveAssetContext() {
    const kind = getProjectVar('kind', defaultKindForFormat());
    const namespace = sanitiseIdentifierSegment(getProjectVar('namespace', ''))
      || defaultNamespace();
    const id = sanitiseIdentifierSegment(
      getProjectVar('id', '')
      || (typeof Project !== 'undefined' && Project ? Project.name : '')
    ) || 'model';

    return {
      namespace,
      kind,
      folder: ASSET_KIND_FOLDERS[kind] || ASSET_KIND_FOLDERS[STRATA_ASSET_KINDS.PROP],
      id
    };
  }

  /**
   * Builds the {@code .strmat} identifier for the active project, e.g.
   * {@code strata:materials/blocks/oak_chair}.
   *
   * @param {object} context - A context from {@link resolveAssetContext}.
   * @returns {string} The namespaced material-file identifier.
   */
  function materialFileIdentifier(context) {
    return `${context.namespace}:materials/${context.folder}/${context.id}`;
  }

  /**
   * Builds the namespaced texture identifier for one material channel, e.g.
   * {@code strata:textures/blocks/oak_chair/wood_roughness}.
   * <p>
   * Deliberately carries no {@code .png} suffix: the engine's
   * {@code StrmatLoader} resolves texture identifiers without an extension and
   * appends one itself, matching every hand-authored asset already shipped
   * under {@code assets/strata/materials}.
   *
   * @param {object} context      - A context from {@link resolveAssetContext}.
   * @param {string} materialName - Sanitised material (texture-group) name.
   * @param {string} suffix       - Channel suffix, empty for the albedo map.
   * @returns {string} The namespaced texture identifier.
   */
  function textureIdentifier(context, materialName, suffix) {
    return `${context.namespace}:textures/${context.folder}/`
      + `${context.id}/${materialName}${suffix}`;
  }

  /**
   * Builds the on-disk path a generated texture is written to inside an asset
   * pack, mirroring {@link textureIdentifier} but with the {@code assets/}
   * prefix and the {@code .png} extension the loader expects to find.
   *
   * @param {object} context      - A context from {@link resolveAssetContext}.
   * @param {string} materialName - Sanitised material (texture-group) name.
   * @param {string} suffix       - Channel suffix, empty for the albedo map.
   * @returns {string} A pack-relative file path.
   */
  function texturePackPath(context, materialName, suffix) {
    return `assets/${context.namespace}/textures/${context.folder}/`
      + `${context.id}/${materialName}${suffix}.png`;
  }

  /**
   * Builds the identifier for a plain, non-PBR entity texture.
   * <p>
   * Entity skins keep single textures flat under the asset folder — only the
   * channel maps of a PBR material get their own sub-directory (see
   * {@link entityMaterialTextureIdentifier}).
   *
   * @param {object} context     - A context from {@link resolveAssetContext}.
   * @param {string} textureName - Sanitised texture name.
   * @returns {string} The namespaced texture identifier.
   */
  function entityTextureIdentifier(context, textureName) {
    return `${context.namespace}:textures/${context.folder}/${context.id}/${textureName}`;
  }

  /** Pack-relative file path matching {@link entityTextureIdentifier}. */
  function entityTexturePackPath(context, textureName) {
    return `assets/${context.namespace}/textures/${context.folder}/`
      + `${context.id}/${textureName}.png`;
  }

  /**
   * Builds the identifier for one channel map of a PBR entity material.
   * <p>
   * PBR channel maps are nested one level deeper than plain textures — each
   * material owns a directory named after itself, keeping the six possible
   * channel maps of a material together and clear of the flat single textures
   * beside them.
   *
   * @param {object} context      - A context from {@link resolveAssetContext}.
   * @param {string} materialName - Sanitised material name.
   * @param {string} channelKey   - Channel key, e.g. {@code "roughness"}.
   * @returns {string} The namespaced texture identifier.
   */
  function entityMaterialTextureIdentifier(context, materialName, channelKey) {
    return `${context.namespace}:textures/${context.folder}/${context.id}/`
      + `${materialName}/${materialName}_${channelKey}`;
  }

  /** Pack-relative file path matching {@link entityMaterialTextureIdentifier}. */
  function entityMaterialTexturePackPath(context, materialName, channelKey) {
    return `assets/${context.namespace}/textures/${context.folder}/${context.id}/`
      + `${materialName}/${materialName}_${channelKey}.png`;
  }

  /**
   * Builds the {@code .strskin} identifier for the active project, e.g.
   * {@code strata:materials/entities/character}.
   * <p>
   * Skins live beside block and prop material files under {@code materials/},
   * differing only in their {@code entities/} sub-folder and file extension.
   *
   * @param {object} context - A context from {@link resolveAssetContext}.
   * @returns {string} The namespaced skin-file identifier.
   */
  function skinFileIdentifier(context) {
    return `${context.namespace}:materials/${context.folder}/${context.id}`;
  }

  // ===============================================================
  // Blockbench PBR Material Extraction
  // ===============================================================

  /**
   * The four channel slots Blockbench's built-in PBR system exposes through
   * {@code Texture#pbr_channel}.  {@code MER} is a single packed image whose
   * red, green and blue components carry metalness, emissive and roughness
   * respectively — the Bedrock texture-set convention Blockbench adopted.
   */
  const PBR_CHANNEL = {
    COLOR:  'color',
    NORMAL: 'normal',
    HEIGHT: 'height',
    MER:    'mer'
  };

  /** Byte offsets of each packed component inside an RGBA MER sample. */
  const MER_COMPONENT_OFFSETS = {
    metallic:  0,
    emission:  1,
    roughness: 2
  };

  /** Channel suffixes appended to generated texture identifiers and file names. */
  const CHANNEL_SUFFIXES = {
    albedo:    '',
    normal:    '_normal',
    height:    '_height',
    metallic:  '_metallic',
    emission:  '_emission',
    roughness: '_roughness'
  };

  /** {@link TextureGroup} is absent on Blockbench builds without the PBR system. */
  const _TextureGroupCls =
    typeof TextureGroup !== 'undefined' ? TextureGroup : null;

  /**
   * Gathers every authored material in the current project.
   * <p>
   * A material is primarily a {@link TextureGroup} flagged {@code is_material},
   * with its member textures bucketed by {@code pbr_channel}.  Any texture that
   * belongs to no material group is still emitted as an albedo-only material so
   * that simple single-texture props export without forcing the author to build
   * a group first — this mirrors the plain-string material form the design
   * document allows for archetypes like stone.
   *
   * @returns {Array<{name:string, group:?object, channels:object}>} Collected materials.
   */
  function collectMaterials() {
    const materials = [];
    const groupedTextureIds = new Set();

    if (_TextureGroupCls) {
      for (const group of (_TextureGroupCls.all || [])) {
        if (!group.is_material) continue;

        const channels = {};
        const members = typeof group.getTextures === 'function'
          ? group.getTextures()
          : Texture.all.filter(tex => tex.group === group.uuid);

        for (const texture of members) {
          groupedTextureIds.add(texture.uuid);
          const channel = texture.pbr_channel || PBR_CHANNEL.COLOR;
          if (!channels[channel]) channels[channel] = texture;
        }

        materials.push({
          name: sanitiseIdentifierSegment(group.name) || 'material',
          group,
          channels
        });
      }
    }

    for (const texture of Texture.all) {
      if (groupedTextureIds.has(texture.uuid)) continue;
      materials.push({
        name: sanitiseIdentifierSegment(texture.name) || 'material',
        group: null,
        channels: { [PBR_CHANNEL.COLOR]: texture }
      });
    }

    return deduplicateMaterialNames(materials);
  }

  /**
   * Ensures every collected material carries a unique variable name.
   * <p>
   * Two texture groups may legitimately share a display name in Blockbench, but
   * a {@code .strmat} keys its materials by name, so a collision would silently
   * drop one of them.  Duplicates gain a numeric suffix instead.
   *
   * @param {Array<object>} materials - Materials from {@link collectMaterials}.
   * @returns {Array<object>} The same list with de-duplicated names.
   */
  function deduplicateMaterialNames(materials) {
    const seen = new Map();
    for (const material of materials) {
      const base = material.name;
      const count = seen.get(base) || 0;
      seen.set(base, count + 1);
      if (count > 0) material.name = `${base}_${count + 1}`;
    }
    return materials;
  }

  /**
   * Reads a Blockbench texture's pixels as raw RGBA bytes.
   * <p>
   * Prefers the texture's own canvas — Blockbench keeps it in sync with the
   * painted layers and creates its context with {@code willReadFrequently}, so
   * no copy is needed.  Falls back to rasterising {@code texture.img} when the
   * canvas is missing or stale.
   *
   * @param {object} texture - The Blockbench {@link Texture} to sample.
   * @returns {{width:number, height:number, data:Uint8ClampedArray}} RGBA pixels.
   * @throws {Error} When the texture has no readable image data.
   */
  function readTexturePixels(texture) {
    const width  = texture.width  || (texture.img && texture.img.naturalWidth)  || 0;
    const height = texture.height || (texture.img && texture.img.naturalHeight) || 0;

    if (!width || !height) {
      throw new Error(
        `[StrataToolKit] - Error - Texture "${texture.name}" has no readable image data`
      );
    }

    const canvasMatches = texture.canvas
      && texture.canvas.width === width
      && texture.canvas.height === height;

    if (canvasMatches && texture.ctx) {
      return { width, height, data: texture.ctx.getImageData(0, 0, width, height).data };
    }

    if (!texture.img) {
      throw new Error(
        `[StrataToolKit] - Error - Texture "${texture.name}" cannot be rasterised for channel splitting`
      );
    }

    const canvas = document.createElement('canvas');
    canvas.width  = width;
    canvas.height = height;
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    ctx.drawImage(texture.img, 0, 0, width, height);
    return { width, height, data: ctx.getImageData(0, 0, width, height).data };
  }

  /**
   * Extracts one component of a packed image into a standalone greyscale PNG.
   * <p>
   * Blockbench stores metalness, emissive and roughness packed into the RGB
   * components of a single MER image, whereas a {@code .strmat} declares those
   * three as independent fields that each take their own texture.  Splitting at
   * export time keeps the material file spec-conformant without asking the
   * engine to learn a packed sampling mode.
   *
   * @param {{width:number, height:number, data:Uint8ClampedArray}} pixels - Source RGBA pixels.
   * @param {number} componentOffset - Byte offset of the component (0=R, 1=G, 2=B).
   * @returns {string} Base64-encoded PNG, without the data-URL prefix.
   */
  function extractChannelPng(pixels, componentOffset) {
    const canvas = document.createElement('canvas');
    canvas.width  = pixels.width;
    canvas.height = pixels.height;

    const ctx = canvas.getContext('2d');
    const out = ctx.createImageData(pixels.width, pixels.height);

    for (let i = 0; i < pixels.data.length; i += 4) {
      const value = pixels.data[i + componentOffset];
      out.data[i]     = value;
      out.data[i + 1] = value;
      out.data[i + 2] = value;
      out.data[i + 3] = 255;
    }

    ctx.putImageData(out, 0, 0);
    return canvas.toDataURL('image/png').replace(/^data:image\/png;base64,/, '');
  }

  /**
   * Rounds a normalised PBR constant to three decimals so the emitted JSON
   * stays readable instead of carrying float noise from the {@code /255}
   * conversion.
   *
   * @param {number} value - The raw value.
   * @returns {number} The rounded value.
   */
  function roundConstant(value) {
    return Math.round(value * 1000) / 1000;
  }

  /**
   * Converts one collected material into its {@code .strmat} entry plus the
   * texture files that entry references.
   * <p>
   * Channel handling follows the material-field reference in the architecture
   * document: {@code albedo} is mandatory and texture-only, {@code height} is
   * texture-only, and {@code metallic}/{@code roughness}/{@code emission} are
   * emitted as split textures when a MER map exists and as float constants
   * derived from the group's {@code mer_value} otherwise.  Channels with
   * neither a texture nor an authored constant are omitted entirely so the
   * engine's own defaults apply.
   *
   * @param {object} material - One entry from {@link collectMaterials}.
   * @param {object} context  - A context from {@link resolveAssetContext}.
   * @returns {{definition:object, files:Array<{path:string, content:string, savetype:string}>}}
   * @throws {Error} When the material declares no albedo texture.
   */
  function buildMaterialRecord(material, context) {
    const files = [];
    const definition = {};

    /**
     * Each emitted file carries its channel key and source texture so callers
     * that re-file these maps under a different layout — the entity skin
     * writer, for one — can match them up without re-deriving paths.
     */
    const emitTexture = (texture, channelKey) => {
      const suffix = CHANNEL_SUFFIXES[channelKey];
      files.push({
        path:     texturePackPath(context, material.name, suffix),
        content:  texture.getBase64(),
        savetype: 'image',
        channel:  channelKey,
        source:   texture
      });
      return textureIdentifier(context, material.name, suffix);
    };

    const colourTexture = material.channels[PBR_CHANNEL.COLOR];
    if (!colourTexture) {
      throw new Error(
        `[StrataToolKit] - Error - Material "${material.name}" has no colour channel; `
        + 'albedo is a required field of the .strmat format'
      );
    }
    definition.albedo = emitTexture(colourTexture, 'albedo');

    const normalTexture = material.channels[PBR_CHANNEL.NORMAL];
    if (normalTexture) definition.normals = emitTexture(normalTexture, 'normal');


    const heightTexture = material.channels[PBR_CHANNEL.HEIGHT];
    if (heightTexture) definition.height = emitTexture(heightTexture, 'height');

    const merTexture = material.channels[PBR_CHANNEL.MER];
    if (merTexture) {
      const pixels = readTexturePixels(merTexture);
      for (const [channelKey, offset] of Object.entries(MER_COMPONENT_OFFSETS)) {
        const suffix = CHANNEL_SUFFIXES[channelKey];
        files.push({
          path:     texturePackPath(context, material.name, suffix),
          content:  extractChannelPng(pixels, offset),
          savetype: 'image',
          channel:  channelKey,
          source:   merTexture
        });
        definition[channelKey] = textureIdentifier(context, material.name, suffix);
      }
    } else {
      /**
       * With no MER map, Blockbench falls back to the group's authored scalar
       * triple, stored 0-255 in {@code material_config.mer_value}.  Normalising
       * to 0-1 yields exactly the constant form the material format expects.
       */
      const config = material.group ? material.group.material_config : null;
      const merValue = config ? config.mer_value : null;
      if (Array.isArray(merValue) && merValue.length >= 3) {
        definition.metallic  = roundConstant(merValue[0] / 255);
        definition.emission  = roundConstant(merValue[1] / 255);
        definition.roughness = roundConstant(merValue[2] / 255);
      }
    }

    return { definition, files };
  }

  /**
   * Schema version written into every generated {@code .strmat}.
   * <p>
   * Its own number rather than the skin's: the two files are written by the same
   * export path but describe different things, and a change to one has no business
   * invalidating the other.
   */
  const STRATA_MATERIAL_VERSION = 1;

  /**
   * Compiles every authored material into a complete {@code .strmat} payload.
   *
   * @param {object} context - A context from {@link resolveAssetContext}.
   * @returns {{json:object, files:Array<object>, materialNames:Array<string>}}
   * @throws {Error} When the project declares no materials at all.
   */
  function compileMaterialFile(context) {
    const materials = collectMaterials();
    if (materials.length === 0) {
      throw new Error(
        '[StrataToolKit] - Error - No textures or PBR material groups found; '
        + 'a .strmat file needs at least one material'
      );
    }

    const json  = { format_version: STRATA_MATERIAL_VERSION, materials: {} };
    const files = [];

    for (const material of materials) {
      const record = buildMaterialRecord(material, context);
      json.materials[material.name] = record.definition;
      files.push(...record.files);
    }

    return { json, files, materialNames: materials.map(m => m.name) };
  }

  /**
   * Maps every Blockbench texture UUID to the key it will be filed under in a
   * {@code .strskin}.
   * <p>
   * The {@code .strentity} texture table stores these keys rather than raw
   * Blockbench texture names, so that a model and its skin agree on one set of
   * names and an importer can look a texture straight up in the skin file.
   * Textures inside a PBR material take {@code {material}_{channel}}; loose
   * textures keep their own sanitised name.
   *
   * @returns {Map<string,string>} Texture UUID → skin texture key.
   */
  function buildSkinTextureKeyIndex() {
    const index = new Map();

    for (const material of collectMaterials()) {
      if (material.group === null) {
        const texture = material.channels[PBR_CHANNEL.COLOR];
        if (texture) index.set(texture.uuid, material.name);
        continue;
      }

      /**
       * The packed MER source is never drawn directly — it only exists to be
       * split — so it is filed under the metallic key purely to keep every
       * texture in the table addressable.
       */
      const channelKeyByPbr = {
        [PBR_CHANNEL.COLOR]:  'albedo',
        [PBR_CHANNEL.NORMAL]: 'normal',
        [PBR_CHANNEL.HEIGHT]: 'height',
        [PBR_CHANNEL.MER]:    'metallic'
      };

      for (const [pbrChannel, texture] of Object.entries(material.channels)) {
        const channelKey = channelKeyByPbr[pbrChannel];
        if (texture && channelKey) index.set(texture.uuid, `${material.name}_${channelKey}`);
      }
    }

    return index;
  }

  /**
   * Maps a Blockbench texture UUID to the material variable that owns it.
   * <p>
   * Face records in a {@code .strprop} reference a material variable by name so
   * the engine can look the face's PBR data up in the accompanying
   * {@code .strmat}; this index is what turns a face's assigned texture into
   * that variable name.
   *
   * @param {Array<object>} materials - Materials from {@link collectMaterials}.
   * @returns {Map<string,string>} Texture UUID → material variable name.
   */
  function buildTextureMaterialIndex(materials) {
    const index = new Map();
    for (const material of materials) {
      for (const channel of Object.values(material.channels)) {
        if (channel && channel.uuid) index.set(channel.uuid, material.name);
      }
    }
    return index;
  }

  // ===============================================================
  // Entity Skin Files (.strskin)
  // ===============================================================

  /**
   * Schema version written into every generated {@code .strskin}.
   */
  const STRATA_SKIN_FORMAT_VERSION = 3;

  /**
   * Channel key order used when emitting a PBR material into a skin file.
   * <p>
   * Unlike the {@code .strmat} format, an entity skin names its albedo channel
   * explicitly ({@code body_albedo}) so that every key in a material block
   * reads the same way and no key silently doubles as the material name.
   */
  const SKIN_CHANNEL_KEYS = ['albedo', 'normal', 'height', 'metallic', 'emission', 'roughness'];

  /**
   * Reports whether a texture contains any partially transparent pixel.
   * <p>
   * Drives the {@code translucent} flag in a skin file so the engine can sort
   * and blend those textures correctly without the author having to mark them
   * by hand. A texture whose pixels cannot be read is reported as opaque —
   * the safe default, since a wrongly translucent surface costs a sorting pass
   * on every frame.
   *
   * @param {object} texture - The Blockbench {@link Texture} to inspect.
   * @returns {boolean} {@code true} when any alpha byte is below 255.
   */
  function isTextureTranslucent(texture) {
    try {
      const pixels = readTexturePixels(texture);
      for (let i = 3; i < pixels.data.length; i += 4) {
        if (pixels.data[i] < 255) return true;
      }
      return false;
    } catch (err) {
      console.warn(
        `[StrataToolKit] - Warning - Could not inspect alpha of "${texture.name}", `
        + `assuming opaque: ${err.message}`
      );
      return false;
    }
  }

  /**
   * Builds one {@code textures} entry for a skin file.
   *
   * @param {string}  identifier  - Namespaced texture identifier for {@code path}.
   * @param {object}  texture     - Source Blockbench {@link Texture}.
   * @param {?number} priority    - Render priority, or {@code null} to omit it.
   * @returns {object} The skin texture entry.
   */
  function buildSkinTextureEntry(identifier, texture, priority) {
    const entry = {
      path:   identifier,
      width:  texture.width  || 16,
      height: texture.height || 16
    };

    /**
     * Channel maps carry neither flag: they are never composited directly, so
     * translucency and draw order are meaningless for them. Only the textures
     * the renderer actually draws — plain textures and material albedos —
     * declare them.
     */
    if (priority !== null) {
      entry.translucent     = isTextureTranslucent(texture);
      entry.render_priority = priority;
    }

    return entry;
  }

  /**
   * Compiles the project's textures and PBR material groups into a complete
   * {@code .strskin} payload plus the texture files it references.
   * <p>
   * Both authoring styles are supported side by side, as an entity commonly
   * needs them together:
   * <ul>
   *   <li>A texture in no material group becomes a plain entry under
   *       {@code textures}, written flat beside the skin.</li>
   *   <li>A {@link TextureGroup} flagged {@code is_material} additionally
   *       contributes a {@code materials} block naming its channel textures,
   *       each written into a directory of the material's own name.</li>
   * </ul>
   * The {@code materials} key is omitted entirely when the project uses plain
   * textures only, so a texture-only entity produces a skin file identical in
   * shape to one authored before materials existed.
   *
   * <p>Render priority follows the texture's position in Blockbench's texture
   * list, so reordering there reorders draw priority here.
   *
   * @param {object} context - A context from {@link resolveAssetContext}.
   * @returns {{json:object, files:Array<object>, materialNames:Array<string>}}
   * @throws {Error} When the project declares no textures at all.
   */
  function compileSkinFile(context) {
    const materials = collectMaterials();
    if (materials.length === 0) {
      throw new Error(
        '[StrataToolKit] - Error - No textures or PBR material groups found; '
        + 'a .strskin file needs at least one texture'
      );
    }

    const json = {
      id:             `${context.namespace}:${context.id}`,
      format_version: STRATA_SKIN_FORMAT_VERSION,
      textures:       {}
    };
    const files         = [];
    const materialBlock = {};

    /** Draw order mirrors the Blockbench texture list, counting from 1. */
    const priorityOf = (texture) => Texture.all.indexOf(texture) + 1;

    for (const material of materials) {
      const isPbrMaterial = material.group !== null;

      if (!isPbrMaterial) {
        const texture = material.channels[PBR_CHANNEL.COLOR];
        const key     = material.name;
        json.textures[key] = buildSkinTextureEntry(
          entityTextureIdentifier(context, key), texture, priorityOf(texture)
        );
        files.push({
          path:     entityTexturePackPath(context, key),
          content:  texture.getBase64(),
          savetype: 'image'
        });
        continue;
      }

      /**
       * A PBR material reuses the .strmat channel resolution — including the
       * MER split — and then re-files the results under the entity layout.
       */
      const record  = buildMaterialRecord(material, context);
      const entries = {};

      for (const channelKey of SKIN_CHANNEL_KEYS) {
        /** {@code normals} is the only .strmat field name that differs from its channel key. */
        const fieldKey = channelKey === 'normal' ? 'normals' : channelKey;
        const value    = record.definition[fieldKey];

        if (value === undefined) continue;

        /**
         * A constant carries no texture to file — it stays inline in the
         * material block exactly as it would in a .strmat.
         */
        if (typeof value === 'number') {
          entries[fieldKey] = value;
          continue;
        }

        const emitted = record.files.find(file => file.channel === channelKey);
        if (!emitted) continue;

        const textureKey = `${material.name}_${channelKey}`;
        json.textures[textureKey] = buildSkinTextureEntry(
          entityMaterialTextureIdentifier(context, material.name, channelKey),
          emitted.source,
          channelKey === 'albedo' ? priorityOf(emitted.source) : null
        );

        files.push({
          path:     entityMaterialTexturePackPath(context, material.name, channelKey),
          content:  emitted.content,
          savetype: 'image'
        });

        entries[fieldKey] = textureKey;
      }

      materialBlock[material.name] = entries;
    }

    if (Object.keys(materialBlock).length > 0) json.materials = materialBlock;

    return { json, files, materialNames: Object.keys(materialBlock) };
  }

  /**
   * Rebuilds Blockbench PBR material groups from a parsed skin file.
   * <p>
   * Each entry in the skin's {@code materials} block becomes a
   * {@link TextureGroup} flagged {@code is_material}, with its member textures
   * assigned the matching {@code pbr_channel}.
   *
   * <p>Only albedo, normal and height map back onto a Blockbench channel. The
   * metallic, emissive and roughness maps were split out of a packed MER image
   * on export and cannot be recombined here, because a {@code .strentity}
   * carries no pixel data to repack — those textures are still created and
   * grouped, but stay unassigned to a channel, and the caller is told so.
   *
   * @param {object}             skin       - The parsed {@code .strskin} JSON.
   * @param {Map<string,object>} textureMap - Texture key → created Texture.
   * @returns {{groups:number, unmapped:Array<string>}} What was rebuilt.
   */
  function applySkinMaterials(skin, textureMap) {
    const result = { groups: 0, unmapped: [] };
    if (!skin || !skin.materials || !_TextureGroupCls) return result;

    /** Skin material field → Blockbench pbr_channel. */
    const channelByField = {
      albedo:  PBR_CHANNEL.COLOR,
      normals: PBR_CHANNEL.NORMAL,
      height:  PBR_CHANNEL.HEIGHT
    };

    for (const materialName in skin.materials) {
      const fields = skin.materials[materialName];
      if (!fields || typeof fields !== 'object') continue;

      const group = new _TextureGroupCls({ name: materialName, is_material: true });
      if (typeof group.add === 'function') group.add(false);
      result.groups++;

      for (const field in fields) {
        const value = fields[field];
        /** Numeric fields are authored constants, not textures. */
        if (typeof value !== 'string') continue;

        const texture = textureMap.get(value);
        if (!texture) continue;

        texture.group = group.uuid;
        const channel = channelByField[field];
        if (channel) {
          texture.pbr_channel = channel;
        } else {
          result.unmapped.push(value);
        }
      }
    }

    return result;
  }

  /**
   * Compiles the active project's material assets in whichever form its asset
   * kind calls for.
   * <p>
   * Blocks and props emit a {@code .strmat}; entities emit a {@code .strskin},
   * which additionally catalogues every plain texture and its draw order. Both
   * come back in the same shape so the export actions stay kind-agnostic.
   *
   * @returns {{context:object, identifier:string, files:Array<object>, materialNames:Array<string>}}
   */
  function compileMaterialAssets() {
    const context  = resolveAssetContext();
    const isEntity = context.kind === STRATA_ASSET_KINDS.ENTITY;

    const compiled   = isEntity ? compileSkinFile(context) : compileMaterialFile(context);
    const extension  = isEntity ? 'strskin' : 'strmat';
    const identifier = isEntity ? skinFileIdentifier(context) : materialFileIdentifier(context);

    const files = [{
      path:     `assets/${context.namespace}/materials/`
        + `${context.folder}/${context.id}.${extension}`,
      content:  JSON.stringify(compiled.json, null, 2),
      savetype: 'text'
    }, ...compiled.files];

    return { context, identifier, files, materialNames: compiled.materialNames };
  }

  /**
   * Loads a {@code .strentity} binary into a brand-new project.
   * <p>
   * Entities never merge into an open project: a skin file describes a
   * complete texture set, and folding one into an existing scene would collide
   * with the textures already there.
   *
   * @param {{content:*, path:string}} file - The imported model file.
   * @returns {boolean} {@code true} when the model loaded.
   */
  function importEntityModel(file) {
    try {
      newProject(format);
      codec.parse(new Uint8Array(file.content), file.path);
      Canvas.updateAll();
      Blockbench.showQuickMessage('Strata entity opened as a new project', 2500);
      return true;
    } catch (err) {
      console.error('[StrataToolKit] - Error - Failed to import entity model:', err);
      Blockbench.showMessageBox({
        title:   'Import Error',
        message: 'Failed to import the entity model.\n\n' + err.message,
        icon:    'error'
      });
      return false;
    }
  }

  /**
   * Applies a {@code .strskin} to the project just imported.
   * <p>
   * Matches skin texture entries to the textures the model created — they share
   * the same keys, see {@link buildSkinTextureKeyIndex} — restoring authored
   * dimensions, rebuilding PBR material groups, and recovering the namespace
   * and asset id from the skin's own {@code id}.
   *
   * @param {{content:*, path:string}} file - The imported skin file.
   */
  function applyImportedSkin(file) {
    try {
      const skin = typeof file.content === 'string'
        ? JSON.parse(file.content)
        : file.content;

      if (!skin || typeof skin.textures !== 'object') {
        throw new Error('The selected file has no "textures" object, so it is not a valid .strskin');
      }

      const byName = new Map(Texture.all.map(texture => [texture.name, texture]));

      for (const key in skin.textures) {
        const entry   = skin.textures[key];
        const texture = byName.get(key);
        if (!texture || !entry) continue;
        if (entry.width)  texture.width  = entry.width;
        if (entry.height) texture.height = entry.height;
      }

      if (typeof skin.id === 'string') {
        const [namespacePart, idPart] = skin.id.includes(':')
          ? skin.id.split(':')
          : [null, skin.id];
        if (namespacePart) setProjectVar('namespace', sanitiseIdentifierSegment(namespacePart));
        if (idPart)        setProjectVar('id',        sanitiseIdentifierSegment(idPart));
      }

      const applied = applySkinMaterials(skin, byName);
      Canvas.updateAll();

      if (applied.unmapped.length > 0) {
        Blockbench.showMessageBox({
          title:   'Skin Partially Applied',
          message: `${applied.groups} material group(s) were rebuilt, but `
            + `${applied.unmapped.length} channel map(s) could not be restored to a `
            + 'Blockbench PBR channel.\n\nBlockbench packs metalness, emissive and roughness '
            + 'into a single MER image, and neither the .strentity nor the .strskin carries '
            + 'pixel data to repack them from. Those textures were created and grouped, but '
            + 'you will need to supply a MER image to edit them.',
          icon:    'warning'
        });
        return;
      }

      Blockbench.showQuickMessage(
        `Skin applied — ${applied.groups} material group(s) rebuilt`, 2500
      );
    } catch (err) {
      console.error('[StrataToolKit] - Error - Failed to apply skin:', err);
      Blockbench.showMessageBox({
        title:   'Skin Import Error',
        message: 'The model was imported, but its skin could not be applied.\n\n' + err.message,
        icon:    'error'
      });
    }
  }

  // ===============================================================
  // Asset Bundle Delivery
  // ===============================================================

  /**
   * Resolves Node's {@code fs} module in the desktop build.
   * <p>
   * Blockbench exposes {@code fs} as a global in its Electron shell; the
   * {@code require} path is a fallback for builds that do not. Returns
   * {@code null} in the web app, where directory writing is unavailable.
   *
   * @returns {?object} The {@code fs} module, or {@code null}.
   */
  function resolveNodeFs() {
    if (typeof fs !== 'undefined' && fs && typeof fs.mkdirSync === 'function') return fs;
    if (typeof require === 'function') {
      try {
        return require('fs');
      } catch (err) {
        console.warn('[StrataToolKit] - Warning - Node fs module unavailable:', err);
      }
    }
    return null;
  }

  /**
   * Writes a set of pack-relative files, preferring a real directory tree on
   * the desktop app and falling back to a single downloadable ZIP on the web.
   * <p>
   * The desktop path asks once for the pack root and then reproduces the full
   * {@code assets/{namespace}/...} hierarchy beneath it, so the export drops
   * straight into an add-on pack with no manual filing.  Every failure raises
   * rather than skipping a file, honouring the fail-fast rule.
   *
   * @param {Array<{path:string, content:*, savetype:string}>} files - Files to write.
   * @param {string} bundleName - Suggested archive name for the ZIP fallback.
   * @returns {Promise<boolean>} {@code true} when the export completed.
   */
  async function deliverAssetBundle(files, bundleName) {
    const nodeFs = resolveNodeFs();

    if (Blockbench.isApp && typeof Blockbench.pickDirectory === 'function' && nodeFs) {
      const root = Blockbench.pickDirectory({
        title:       'Select the asset pack root (the folder containing "assets")',
        resource_id: 'strata_asset_pack'
      });
      if (!root) return false;

      for (const file of files) {
        const fullPath = `${root}/${file.path}`;
        nodeFs.mkdirSync(fullPath.substring(0, fullPath.lastIndexOf('/')), { recursive: true });
        Blockbench.writeFile(fullPath, {
          content:  file.content,
          savetype: file.savetype
        });
      }

      Blockbench.showQuickMessage(`Exported ${files.length} Strata asset file(s)`, 2500);
      return true;
    }

    if (typeof JSZip === 'undefined') {
      throw new Error(
        '[StrataToolKit] - Error - Multi-file export needs either the desktop app '
        + '(to write an asset folder) or JSZip (to build an archive); neither is available'
      );
    }

    const zip = new JSZip();
    for (const file of files) {
      /**
       * Three savetypes reach here. Images are base64 strings and say so;
       * skins and prop models are text; an entity model is a Uint8Array, which
       * JSZip stores as bytes natively — so only the base64 flag has to be set,
       * and only for images.
       */
      zip.file(file.path, file.content, { base64: file.savetype === 'image' });
    }

    const archive = await zip.generateAsync({ type: 'blob' });
    Blockbench.export({
      type:       'Strata Asset Bundle',
      extensions: ['zip'],
      name:       bundleName,
      content:    archive,
      savetype:   'zip'
    });
    return true;
  }

  // ===============================================================
  // Strata Prop Codec — JSON block/prop model format (.strprop)
  // ===============================================================

  /**
   * Vanilla-shaped JSON (textures / elements / faces / display) with three
   * Strata-specific departures:
   * <ul>
   *   <li>Authored in a 0-32 model space rather than vanilla's 0-16.
   *       {@code block_size: 32} on the {@link ModelFormat} rescales
   *       Blockbench's grid and guides to match, so 32 units is one in-game
   *       block exactly as vanilla's 16 is.</li>
   *   <li>Carries an explicit {@code strata_format} marker so the engine — and
   *       this plugin — can tell a {@code .strprop} apart from a vanilla model
   *       even when the file is renamed or arrives without an extension.</li>
   *   <li>Carries {@code strata_type} plus the namespace and asset name the
   *       project was authored with, and references its PBR data through a
   *       {@code materials} identifier pointing at the companion
   *       {@code .strmat} file.</li>
   * </ul>
   */
  const STRATA_PROP_MARKER  = 'strata_prop';
  const STRATA_PROP_VERSION = 2;

  class StrataPropCodec extends Codec {
    constructor() {
      super('strata_prop', {
        name:        'Strata Prop Format',
        extension:   'strprop',
        remember:    true,
        load_filter: {
          type:       'json',
          extensions: ['strprop']
        }
      });
    }

    // ------------------------------------------------------------------------
    // compile() — Export from Blockbench to JSON .strprop
    // ------------------------------------------------------------------------
    compile(options = {}) {
      const context   = resolveAssetContext();
      const materials = collectMaterials();
      const materialIndex = buildTextureMaterialIndex(materials);

      const model = {
        // ---- differentiator fields --------------------------------------
        /*
         * "format_version", spelled the same way every other Strata format spells
         * it. .strmat and .strskin always did; .strprop alone said
         * "strata_format_version", which meant the engine's shared reader had one
         * format to make an exception for. The engine still reads the old spelling
         * from files already exported, and says so once when it does.
         */
        format_version: STRATA_PROP_VERSION,
        // ---- authoring variables, round-tripped on import ---------------
        strata_type:  context.kind,
        id:           context.id,
        /**
         * Identifier of the companion {@code .strmat}.  Fully namespaced, so
         * the file itself carries no separate namespace field — the engine
         * resolves this to
         * {@code assets/{namespace}/materials/{folder}/{id}.strmat}, and face
         * records below name a variable inside that file.
         */
        materials:    materialFileIdentifier(context),
        // ---- vanilla-shaped body, just wider coordinates ----------------
        credit:       Project.credit || undefined,
        texture_size: [Project.texture_width || 32, Project.texture_height || 32],
        textures:     {},
        elements:     [],
        display:      {}
      };

      // ---- textures -----------------------------------------------------
      Texture.all.forEach((tex, index) => {
        model.textures[tex.id || String(index)] = tex.name;
      });

      // ---- elements (cubes only — props don't need mesh/bone support) --
      Outliner.elements.forEach(el => {
        if (!(el instanceof _Cube)) return;

        const element = {
          name:   el.name,
          from:   el.from.slice(),   // 0-32 space, authored directly — no /2 rescale needed
          to:     el.to.slice(),
          faces:  {}
        };

        if (el.rotation && el.rotation.some(r => r !== 0)) {
          const axisIndex = el.rotation.findIndex(r => r !== 0);
          element.rotation = {
            angle:  el.rotation[axisIndex],
            axis:   ['x', 'y', 'z'][axisIndex],
            origin: el.origination ? el.origination.slice() : el.origin.slice()
          };
        }

        for (const key in el.faces) {
          const face = el.faces[key];
          if (!face || face.texture === null || face.texture === undefined) continue;

          const tex = face.getTexture ? face.getTexture() : null;
          /**
           * The material variable this face samples.  Emitted alongside the
           * legacy {@code texture} reference so the engine can look the face's
           * full PBR record up in the companion {@code .strmat}, while
           * Blockbench still round-trips the raw texture assignment on import.
           */
          const materialName = tex ? materialIndex.get(tex.uuid) : undefined;

          element.faces[key] = {
            // UV stays keyed to texture pixels, independent of the 0-32 model
            // space — only bump this if you also raise texture resolution.
            uv:        face.uv ? face.uv.slice() : [0, 0, 16, 16],
            texture:   tex ? '#' + tex.id : undefined,
            material:  materialName ? '#' + materialName : undefined,
            rotation:  face.rotation || undefined,
            cullface:  face.cullface || undefined,
            tintindex: (typeof face.tint === 'number' && face.tint >= 0) ? face.tint : undefined
          };
        }

        model.elements.push(element);
      });

      if (options.raw) return model;
      return typeof autoStringify === 'function' ? autoStringify(model) : JSON.stringify(model, null, 2);
    }

    // ------------------------------------------------------------------------
    // parse() — Import a .strprop file into Blockbench
    // ------------------------------------------------------------------------
    parse(modelData, path) {
      const model = typeof modelData === 'string' ? JSON.parse(modelData) : modelData;

      // ---- differentiator check -----------------------------------------
      /**
       * A Strata prop is identified by its {@code format_version}. Files exported
       * before the field was spelled the same way as every other Strata format
       * carry {@code strata_format_version}, and older ones again carry the
       * {@code strata_format} string, so both keep importing.
       */
      const propVersion = typeof model.format_version === 'number'
        ? model.format_version
        : model.strata_format_version;

      const isStrataProp = typeof propVersion === 'number'
        || model.strata_format === STRATA_PROP_MARKER;

      if (!isStrataProp) {
        Blockbench.showMessageBox({
          title:   'Not a Strata Prop file',
          message: 'This file carries no "format_version", so it doesn\'t ' +
                    'look like a valid .strprop model (it may be a vanilla Java ' +
                    'Block/Item model — try importing it with that format instead).',
          icon:    'error'
        });
        return;
      }
      if (propVersion > STRATA_PROP_VERSION) {
        Blockbench.showQuickMessage(
          `This .strprop file uses a newer format version (${propVersion}) ` +
          `than this plugin supports (${STRATA_PROP_VERSION}). Some data may not import correctly.`,
          4000
        );
      }

      newProject(propFormat);
      Project.texture_width  = model.texture_size?.[0] || 32;
      Project.texture_height = model.texture_size?.[1] || 32;
      if (model.credit) Project.credit = model.credit;

      /**
       * Restore the authoring variables.  Files written before {@code strata_type}
       * existed (format version 1) carry no kind, and are treated as props —
       * the behaviour those files were exported with.
       */
      setProjectVar('kind',
        model.strata_type === STRATA_ASSET_KINDS.BLOCK
          ? STRATA_ASSET_KINDS.BLOCK
          : STRATA_ASSET_KINDS.PROP);

      const restoredId = model.id || model.asset_name;
      if (restoredId) setProjectVar('id', restoredId);

      /**
       * The namespace is no longer stored as its own field — it is recovered
       * from the fully qualified {@code materials} identifier, which is where
       * it already lives. Older files that still carry an explicit
       * {@code namespace} field fall back to it.
       */
      const materialRef = typeof model.materials === 'string' ? model.materials : '';
      const namespaceFromRef = materialRef.includes(':') ? materialRef.split(':')[0] : '';
      const restoredNamespace = namespaceFromRef || model.namespace;
      if (restoredNamespace) setProjectVar('namespace', restoredNamespace);

      // ---- textures -------------------------------------------------------
      const textureMap = {};
      for (const key in model.textures || {}) {
        const value = model.textures[key];
        const tex = new Texture({ name: value }).add(false);
        textureMap['#' + key] = tex;
      }

      // ---- elements ---------------------------------------------------------
      (model.elements || []).forEach(elDef => {
        const cube = new _Cube({
          name: elDef.name || 'cube',
          from: elDef.from,
          to:   elDef.to
        });

        if (elDef.rotation) {
          const axisIndex = { x: 0, y: 1, z: 2 }[elDef.rotation.axis] ?? 1;
          cube.rotation = [0, 0, 0];
          cube.rotation[axisIndex] = elDef.rotation.angle;
          cube.origin = elDef.rotation.origin || [16, 16, 16];
        }

        for (const key in elDef.faces || {}) {
          const faceDef = elDef.faces[key];
          if (!cube.faces[key]) continue;
          cube.faces[key].uv = faceDef.uv || [0, 0, 16, 16];
          cube.faces[key].rotation = faceDef.rotation || 0;
          if (faceDef.cullface) cube.faces[key].cullface = faceDef.cullface;
          if (typeof faceDef.tintindex === 'number') cube.faces[key].tint = faceDef.tintindex;
          if (faceDef.texture && textureMap[faceDef.texture]) {
            cube.faces[key].texture = textureMap[faceDef.texture].uuid;
          }
        }

        cube.init();
      });

      Canvas.updateAll();
    }
  }

  /**
   * Surfaces an export failure to the user and the console.
   * <p>
   * Export paths must never fail silently, so every catch routes here: the
   * console keeps the stack for diagnosis while the message box tells the
   * author which stage broke and why.
   *
   * @param {string} stage - What was being exported, e.g. {@code "materials"}.
   * @param {Error}  error - The raised error.
   */
  function reportExportFailure(stage, error) {
    console.error(`[StrataToolKit] - Error - Failed to export ${stage}:`, error);
    Blockbench.showMessageBox({
      title:   'Export Failed',
      message: `Failed to export ${stage}.\n\n${error.message}`,
      icon:    'error'
    });
  }

  // ===============================================================
  // Strata Project Settings Dialog
  // ===============================================================

  /**
   * Presents the authoring variables — asset kind, asset name and namespace —
   * for the active project.
   * <p>
   * Shown automatically when a Strata Prop project is created so the kind is
   * chosen up front, and reachable afterwards through the File menu so any of
   * the three can be changed without recreating the project. A blank namespace
   * defers to the plugin-wide setting rather than hardcoding {@code strata}.
   *
   * @param {{isNew:boolean}} [options] - Presentation hints.
   */
  function showStrataProjectDialog(options = {}) {
    if (typeof Project === 'undefined' || !Project) {
      Blockbench.showMessageBox({
        title:   'No Project Open',
        message: 'Open or create a Strata Prop or Entity project before editing its Strata settings.',
        icon:    'error'
      });
      return;
    }

    const context = resolveAssetContext();

    /**
     * The kind picker is only meaningful for {@code .strprop} projects. An
     * entity project's kind is fixed by its format, so the field is omitted
     * rather than shown as a pointless single-option select.
     */
    const isEntity = context.kind === STRATA_ASSET_KINDS.ENTITY;
    const form = {};

    if (!isEntity) {
      form.kind = {
        label:   'Asset Type',
        type:    'select',
        value:   context.kind,
        options: {
          [STRATA_ASSET_KINDS.BLOCK]: 'Block',
          [STRATA_ASSET_KINDS.PROP]:  'Prop'
        }
      };
    }

    form.id = {
      label:       'Asset ID',
      type:        'text',
      value:       context.id,
      description: 'Used as the folder and file name for generated materials and textures.'
    };
    form.namespace = {
      label:       'Namespace',
      type:        'text',
      value:       sanitiseIdentifierSegment(getProjectVar('namespace', '')),
      placeholder: defaultNamespace(),
      description: `Leave blank to use the plugin default ("${defaultNamespace()}").`
    };
    form.pattern_hint = {
      type: 'info',
      text: 'Generated identifiers follow '
        + `\`{namespace}:materials/${context.folder}/{id}\` and `
        + `\`{namespace}:textures/${context.folder}/{id}/{material}\`.`
    };

    const dialog = new Dialog({
      id:    'strata_project_settings',
      title: options.isNew ? 'New Strata Project' : 'Strata Project Settings',
      form,

      onConfirm(formData) {
        if (!isEntity) setProjectVar('kind', formData.kind);
        setProjectVar('id',        sanitiseIdentifierSegment(formData.id));
        setProjectVar('namespace', sanitiseIdentifierSegment(formData.namespace));
        dialog.hide();

        const resolved = resolveAssetContext();
        Blockbench.showQuickMessage(
          `Strata ${resolved.kind}: ${materialFileIdentifier(resolved)}`, 3000
        );
      }
    });

    dialog.show();
  }

  // ===============================================================
  // PLUGIN REGISTRATION
  // ===============================================================

  Plugin.register('strata_engine_tool_kit', {
    title:       'Strata Engine Tool Kit',
    author:      'SandyMandy',
    description: 'Adds format support for Strata Engine models, materials and animations. '
      + 'Supports Group-bone rigs, BB5 Armature skinned meshes with bone physics flags, '
      + 'block/prop asset kinds, a configurable namespace, and PBR material export to .strmat.',
    icon:        'icon-objects',
    version:     STRATA_FORMAT_VERSION,
    variant:     'both',

    onload() {
      /**
       * Plugin-wide default namespace.  Every generated identifier reads
       * through {@link defaultNamespace}, so changing this once retargets all
       * exports that have not set a per-project override.
       */
      namespaceSetting = new Setting('strata_namespace', {
        name:        'Strata Default Namespace',
        description: 'Namespace used for generated Strata identifiers when a project sets no override.',
        category:    'export',
        type:        'text',
        value:       FALLBACK_NAMESPACE
      });

      codec = new StrataCodec();

      /**
       * BB5.1 reworked animation export around {@link AnimationCodec}, which is
       * registered separately from the model codec and attached to the format as
       * {@code animation_codec}. It is not the pre-5.1 {@link Codec} shape and
       * does not live in {@code Codec.codecs}.
       *
       * <p>Guarded because the class does not exist in BB ≤ 4.x, where the
       * plugin still loads and still exports geometry.
       */
      if (typeof AnimationCodec !== 'undefined') {
        animCodec = new AnimationCodec('stranim', {
          multiple_per_file: true,
          compileFile(animations) {
            return compileAnimationFile(animations || []);
          },
          exportFile(path, save_as) {
            exportAnimations();
          }
        });
      }

      format = new ModelFormat({
        id:              'strata_entity_format',
        name:            'Strata Entity Model',
        description:     'Binary entity model format for Strata Engine (.strentity)',
        icon:            'icon-objects',
        category:        'minecraft',
        target:          ['Modded Entity'],
        codec,
        animation_codec: animCodec,
        block_size:    32,       // rescales the viewport grid so 32 units = 1 block
        meshes:          true,
        bone_rig:        true,
        /**
         * Without this there is no way to add an armature at all: the outliner's
         * armature option is gated on the format declaring it, so the plugin has been
         * exporting an armature section, reading one back, and skinning meshes to bones
         * that could not be created in the first place.
         *
         * <p>Both rigs are enabled together on purpose. A group bone moves its geometry
         * rigidly and an armature bone deforms a mesh by weight; a Strata model uses
         * group bones for the parts that swing and an armature where something has to
         * bend, so the format needs both rather than a choice between them.
         */
        armature_rig:    true,
        centered_grid:   true,
        rotate_cubes:    true,
        stretch_cubes:   true,
        per_texture_uv_size: true,
        pbr:             true,
        /**
         * Without this the timeline is unreachable in the one format that needs
         * it. {@code animation_mode} defaults to false and was never set, so the
         * plugin has advertised animation support in its description while making
         * it impossible to author a single keyframe.
         */
        animation_mode:  true
      });

      /**
       * Entity projects open the same Strata settings dialog as props instead
       * of Blockbench's stock project window, so the asset id and namespace —
       * which every generated skin and texture path is built from — are settled
       * before authoring starts. The asset kind is fixed to entity by the
       * format, so the dialog omits the kind picker.
       */
      format.new = function() {
        if (!newProject(format)) return false;
        setProjectVar('kind', STRATA_ASSET_KINDS.ENTITY);
        showStrataProjectDialog({ isNew: true });
        return true;
      };

      // ---- Model Export -------------------------------------------------------
      modelExportAction = new Action('export_strata_entity_model', {
        name:        'Export Strata Entity Model',
        icon:        'save',
        description: 'Export the entity model to the Strata binary format (.strentity)',
        category:    'file',
        condition:   () => Format === format,

        async click() {
          const rootGroupBones = Outliner.root.filter(e => e instanceof Group);
          const armatures      = _ArmatureCls ? (_ArmatureCls.all || []) : [];

          if (rootGroupBones.length === 0 && armatures.length === 0) {
            Blockbench.showMessageBox({
              title:   'Export Error',
              message: 'No bones or armatures found. Strata models require at least one root bone or an armature.',
              icon:    'error'
            });
            return;
          }

          if (rootGroupBones.length > 1) {
            Blockbench.showMessageBox({
              title:   'Export Error',
              message: `Strata models must have exactly one root bone. Your model currently has ${rootGroupBones.length} root bones.`,
              icon:    'error'
            });
            return;
          }

          const modelId = await new Promise(resolve => {
            const dialog = new Dialog({
              title: 'Model ID',
              form: {
                namespace: { label: 'Namespace', value: defaultNamespace() },
                name:      { label: 'Name',      value: Project.name || 'model' }
              },
              onConfirm(data) { resolve(`${data.namespace}:${data.name}`); dialog.hide(); },
              onCancel()      { resolve(null); dialog.hide(); }
            });
            dialog.show();
          });

          if (!modelId) return;

          const modelContent = codec.compile({ modelId });
          Blockbench.export({
            type:       'Strata Entity Model',
            extensions: ['strentity', 'strmodel'],
            name:       Project.name || 'model',
            content:    modelContent,
            /**
             * Required now that compile() returns a Uint8Array. Without it BB
             * writes the buffer through its text path, which stringifies it into
             * a comma-separated list of byte values — a file that is both far
             * larger than the model and not the model.
             */
            savetype:   'binary'
          });
        }
      });

      // ---- Model Import -------------------------------------------------------
      modelImportAction = new Action('import_strata_entity_model', {
        name:        'Import Strata Entity Model',
        icon:        'folder_open',
        description: 'Import an entity model (.strentity) together with its skin file (.strskin) as a new project',
        category:    'file',

        /**
         * An entity is imported as a pair: the geometry binary and the skin
         * that names its textures and materials. Both are asked for in turn,
         * and the result always opens as a new project — an entity's skin
         * defines a complete texture set, so merging it into whatever happens
         * to be open would collide with the existing one.
         */
        click() {
          Blockbench.import({
            extensions: ['strentity', 'strmodel'],
            type:       'Strata Entity Model',
            readtype:   'binary',
            title:      'Step 1 of 2 — Select the entity model (.strentity)'
          }, modelFiles => {
            const modelFile = modelFiles[0];
            if (!modelFile) return;
            if (!importEntityModel(modelFile)) return;

            /**
             * The skin is applied after the model rather than alongside it, so
             * that cancelling this second picker still leaves a usable project
             * — the geometry is already in, just with unstyled textures.
             */
            Blockbench.import({
              extensions: ['strskin'],
              type:       'Strata Skin',
              readtype:   'text',
              title:      'Step 2 of 2 — Select the matching skin file (.strskin)'
            }, skinFiles => {
              if (skinFiles && skinFiles[0]) applyImportedSkin(skinFiles[0]);
            });
          });
        }
      });

      // ---- Animation Export ---------------------------------------------------
      animExportAction = new Action('export_strata_entity_animation', {
        name:        'Export Strata Entity Animations',
        icon:        'movie',
        description: 'Export every animation in this project to the Strata binary clip '
          + 'format (.stranim)',
        category:    'file',
        condition:   () => Format === format,
        click()      { exportAnimations(); }
      });

      // ---- Physics Armatures --------------------------------------------------
      armaturePhysicsAction = new Action('strata_physics_armatures', {
        name:        'Strata Physics Armatures',
        icon:        'animation',
        description: 'Tag armatures the solver drives, so the animation does not',
        category:    'file',
        condition:   () => Format === format,
        click()      { showArmaturePhysicsDialog(); }
      });

      // ---- Animation Import ---------------------------------------------------
      animImportAction = new Action('import_strata_entity_animation', {
        name:        'Import Strata Entity Animations',
        icon:        'movie_filter',
        description: 'Read a .stranim back into this project as editable animations',
        category:    'file',
        condition:   () => Format === format,

        /**
         * Into the open project, not a new one. A clip carries no geometry - it is a set
         * of curves naming bones - so the only project it means anything in is the one
         * holding the rig it was authored against.
         */
        click() {
          Blockbench.import({
            extensions: ['stranim'],
            type:       'Strata Entity Animation',
            readtype:   'binary',
            title:      'Select the animations to import (.stranim)'
          }, files => {
            const file = files[0];
            if (!file) return;
            try {
              importAnimations(new Uint8Array(file.content));
            } catch (err) {
              console.error('[StrataToolKit] - Import failed -', err);
              Blockbench.showMessageBox({
                title:   'Animation Import Failed',
                message: String(err && err.message ? err.message : err),
                icon:    'error'
              });
            }
          });
        }
      });

      MenuBar.addAction(modelExportAction, 'file.export');
      MenuBar.addAction(animExportAction,  'file.export');
      MenuBar.addAction(modelImportAction, 'file.import');
      MenuBar.addAction(animImportAction,  'file.import');
      MenuBar.addAction(armaturePhysicsAction, 'file');

      // ---- Strata Prop (block/item) format ---------------------------------
      propCodec = new StrataPropCodec();

      propFormat = new ModelFormat({
        id:            'strata_prop_format',
        name:          'Strata Prop Model',
        description:   'JSON block/item model format for Strata Engine (.strprop). ' +
                        'Uses a 0-32 model space — double vanilla resolution.',
        icon:          'icon-blockbench_file',
        category:      'minecraft',
        target:        ['Java Block/Item'],
        codec:         propCodec,
        block_size:    32,       // rescales the viewport grid so 32 units = 1 block
        box_uv:        true,
        optional_box_uv: true,
        single_texture: false,
        java_face_properties: true,
        rotate_cubes:  true,
        uv_rotation:   true,
        pbr:           true
      });
      propCodec.format = propFormat;

      /**
       * Blockbench's default {@code ModelFormat#new} creates the project and
       * opens the project window.  Wrapping it lets the asset kind, name and
       * namespace be chosen at creation time — the kind in particular decides
       * which asset sub-folder every generated identifier is routed through, so
       * it is far cheaper to settle before authoring begins.
       */
      propFormat.new = function() {
        if (!newProject(propFormat)) return false;
        setProjectVar('kind', STRATA_ASSET_KINDS.PROP);
        showStrataProjectDialog({ isNew: true });
        return true;
      };

      propSettingsAction = new Action('strata_project_settings', {
        name:        'Strata Project Settings',
        icon:        'settings',
        description: 'Change the asset type, asset id and namespace of this Strata project',
        category:    'file',
        condition:   () => Format === propFormat || Format === format,
        click() {
          showStrataProjectDialog({ isNew: false });
        }
      });

      propExportAction = new Action('export_strata_prop_model', {
        name:        'Export Strata Prop Model',
        icon:        'save',
        description: 'Export model to the Strata prop JSON format (.strprop)',
        category:    'file',
        condition:   () => Format === propFormat,
        click() {
          try {
            const context = resolveAssetContext();
            Blockbench.export({
              type:       'Strata Prop Model',
              extensions: ['strprop'],
              name:       context.id,
              content:    propCodec.compile()
            });
          } catch (err) {
            reportExportFailure('model', err);
          }
        }
      });

      // ---- Material Export ----------------------------------------------------
      materialExportAction = new Action('export_strata_material', {
        name:        'Export Strata Materials',
        icon:        'palette',
        description: 'Export the project\'s textures and PBR material groups — a .strmat '
          + 'for blocks and props, a .strskin for entities — plus every texture they reference',
        category:    'file',
        condition:   () => Format === propFormat || Format === format,

        async click() {
          try {
            const compiled = compileMaterialAssets();
            const written  = await deliverAssetBundle(
              compiled.files, `${compiled.context.id}_materials`
            );
            if (written) {
              console.log(`[StrataToolKit] - Exported - ${compiled.identifier} `
                + `(${compiled.materialNames.length} material(s))`);
            }
          } catch (err) {
            reportExportFailure('materials', err);
          }
        }
      });

      // ---- Full Asset Bundle Export -------------------------------------------
      bundleExportAction = new Action('export_strata_asset_bundle', {
        name:        'Export Strata Asset Bundle',
        icon:        'inventory_2',
        description: 'Export the model, its material or skin file and every generated '
          + 'texture as one asset tree',
        category:    'file',
        condition:   () => Format === propFormat || Format === format,

        async click() {
          try {
            const compiled = compileMaterialAssets();
            const context  = compiled.context;
            const isEntity = context.kind === STRATA_ASSET_KINDS.ENTITY;

            const modelFile = isEntity
              ? {
                path:     `assets/${context.namespace}/models/`
                  + `${context.folder}/${context.id}.strentity`,
                content:  codec.compile({ modelId: `${context.namespace}:${context.id}` }),
                /** Binary, unlike the .strprop beside it, which genuinely is JSON. */
                savetype: 'binary'
              }
              : {
                path:     `assets/${context.namespace}/models/`
                  + `${context.folder}/${context.id}.strprop`,
                content:  propCodec.compile(),
                savetype: 'text'
              };

            const files = [modelFile, ...compiled.files];

            /*
             * Clips ride along when the project has any. An entity's animations belong
             * with the model they were authored against — the fingerprint inside them
             * only matches this skeleton — so shipping the bundle without them produces
             * a character that loads and stands still.
             */
            const animations = isEntity && typeof Animation !== 'undefined'
              ? (Animation.all || []) : [];
            if (animations.length > 0) {
              files.push({
                path:     `assets/${context.namespace}/animations/`
                  + `${context.folder}/${context.id}.stranim`,
                content:  compileAnimationFile(animations),
                savetype: 'binary'
              });
            }

            const written = await deliverAssetBundle(files, context.id);
            if (written) {
              console.log(`[StrataToolKit] - Exported - Asset bundle for `
                + `${context.namespace}:${context.folder}/${context.id} `
                + `(${files.length} file(s))`);
            }
          } catch (err) {
            reportExportFailure('asset bundle', err);
          }
        }
      });

      propImportAction = new Action('import_strata_prop_model', {
        name:        'Import Strata Prop Model',
        icon:        'folder_open',
        description: 'Import a Strata prop model (.strprop)',
        category:    'file',
        click() {
          Blockbench.import({
            extensions: ['strprop'],
            type:       'Strata Prop Model',
            readtype:   'text'
          }, files => {
            files.forEach(file => {
              try {
                propCodec.parse(file.content, file.path);
              } catch (err) {
                console.error('[StrataToolKit] Prop import error:', err);
                Blockbench.showMessageBox({
                  title:   'Import Error',
                  message: 'Failed to import prop model: ' + err.message
                });
              }
            });
          });
        }
      });

      MenuBar.addAction(propExportAction,     'file.export');
      MenuBar.addAction(materialExportAction, 'file.export');
      MenuBar.addAction(bundleExportAction,   'file.export');
      MenuBar.addAction(propImportAction,     'file.import');
      MenuBar.addAction(propSettingsAction,   'file');

      console.log(`[StrataToolKit] - Loaded - Strata Engine Tool Kit v${STRATA_FORMAT_VERSION}`);
    },

    onunload() {
      codec.delete();
      format.delete();
      modelExportAction.delete();
      modelImportAction.delete();
      animExportAction.delete();
      animImportAction.delete();
      armaturePhysicsAction.delete();
      propCodec.delete();
      propFormat.delete();
      propExportAction.delete();
      propImportAction.delete();
      propSettingsAction.delete();
      materialExportAction.delete();
      bundleExportAction.delete();
      if (namespaceSetting && typeof namespaceSetting.delete === 'function') {
        namespaceSetting.delete();
      }
    }
  });

})();