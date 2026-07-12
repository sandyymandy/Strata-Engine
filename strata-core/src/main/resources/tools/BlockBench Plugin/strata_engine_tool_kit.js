(function() {

  // ============================================================================
  // Version & BB5 Compat Aliases
  // ============================================================================

  const STRATA_FORMAT_VERSION = 3.1;

  let codec, format;
  let modelExportAction, modelImportAction;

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

  // ============================================================================
  // BINARY WRITER
  // ============================================================================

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

  // ============================================================================
  // BINARY READER
  // ============================================================================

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

  // ============================================================================
  // HELPER FUNCTIONS
  // ============================================================================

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

  // ============================================================================
  // ARMATURE HELPERS (BB5 Only)
  // ============================================================================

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

  // ============================================================================
  // BASE64 HELPERS
  // ============================================================================

  /**
   * Encodes a Uint8Array to a base64 string.
   * <p>
   * Processes in 32 KB chunks via {@code String.fromCharCode.apply} so that
   * the call-stack limit is never hit even for multi-MB model buffers.
   *
   * @param {Uint8Array} buffer - Raw binary data to encode.
   * @returns {string} Base64-encoded string.
   */
  function uint8ArrayToBase64(buffer) {
    let binary = '';
    const chunkSize = 0x8000;
    for (let i = 0; i < buffer.length; i += chunkSize) {
      binary += String.fromCharCode.apply(
        null, buffer.subarray(i, Math.min(i + chunkSize, buffer.length))
      );
    }
    return btoa(binary);
  }

  /**
   * Decodes a base64 string back to a Uint8Array.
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

  // ============================================================================
  // CODEC IMPLEMENTATION
  // ============================================================================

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
       */
      super('strmodel', {
        name:        'Strata Binary Format',
        extension:   'strmodel',
        remember:    false,
        load_filter: {
          extensions: ['strmodel'],
          type:       'Strata Model'
        }
      });
    }

    // ==========================================================================
    // compile() — Export from Blockbench to binary .strmodel
    //
    // Binary layout (v3.0):
    //   [HEADER 64 bytes]
    //   [STRING TABLE]
    //   [TEXTURES]
    //   [GROUP BONES]       ← legacy Bedrock-style Group hierarchy
    //   [MESHES]            ← regular + skinned; skinned carry armatureIndex + skin data
    //   [CUBOIDS]
    //   [ARMATURES]         ← NEW in v3.0; ArmatureBone skeleton + per-bone metadata
    // ==========================================================================
    compile(options = {}) {
      const writer      = new BinaryWriter();
      const stringTable = [];
      const stringMap   = new Map();

      function addString(str) {
        if (!stringMap.has(str)) { stringMap.set(str, stringTable.length); stringTable.push(str); }
        return stringMap.get(str);
      }

      addString(options.modelId || 'strata:model');

      // ---- Textures -----------------------------------------------------------
      const textureData     = [];
      const textureIndexMap = new Map();
      Texture.all.forEach(tex => {
        const idx = addString(tex.name);
        textureIndexMap.set(tex.name, textureData.length);
        textureData.push({ nameIndex: idx, width: tex.width || 16, height: tex.height || 16 });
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
            const physicsFlag = (bone.name || '').startsWith('ph_') ? 2 : 0;
            const boneFlags   = (bone.visibility === false ? 1 : 0) | physicsFlag;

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

      // =========================================================================
      // Write binary
      // =========================================================================

      // -- Header (64 bytes total) ----------------------------------------------
      /**
       * v3.0 header layout vs v2.0:
       *   Bytes 18-19 changed from the first two reserved bytes to armatureCount.
       *   Bytes 20-23 are stringTableSize (uint32).
       *   Bytes 48-63 are the remaining 16 reserved bytes (was 18 in v2.0).
       */
      writer.writeFixedString('STRM', 4);
      writer.writeUInt16(301);                     // version 3.1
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
      for (let i = 0; i < 16; i++) writer.writeUInt8(0); // 16 reserved (was 18 in v2.0)

      // -- String table ---------------------------------------------------------
      for (const s of stringTable) writer.writeString(s);

      // -- Textures -------------------------------------------------------------
      for (const tex of textureData) {
        writer.writeUInt16(tex.nameIndex);
        writer.writeUInt16(tex.width);
        writer.writeUInt16(tex.height);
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
       *   uint16   boneCount
       *   For each bone:
       *     uint16   nameIndex
       *     int16    parentIndex  (-1 = root bone inside armature)
       *     float32x3 head (origin / pivot)
       *     float32x3 rotation   (rest-pose Euler angles, degrees)
       *     float32  length
       *     uint8    boneFlags   (bit 0 = hidden, bit 1 = physics_simulated)
       */
      for (const arm of armatureDataList) {
        writer.writeUInt16(arm.nameIndex);
        writer.writeVector3(arm.origin);
        writer.writeInt16(arm.parentGroupBoneIndex); // -1 = root; new in v3.1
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
       * Wrap the raw STRM binary in a JSON envelope so that Blockbench's
       * built-in file-open path (which runs JSON.parse on every file) can load
       * .strmodel files via Ctrl+O / "Open Model".  The binary is base64-encoded
       * inside the "binary" key.  parse() decodes it transparently.
       */
      return JSON.stringify({
        strmodel_version: STRATA_FORMAT_VERSION.toFixed(1),
        binary: uint8ArrayToBase64(writer.toBuffer())
      });
    }

    // ==========================================================================
    // parse() — Load or merge a binary .strmodel into Blockbench
    //
    // Called with options.merge = true  → elements are added to the existing
    //   Strata Model project; textures with matching names are reused.
    // Called with options.merge = false → the caller must have already called
    //   newProject(format) before invoking parse().
    //
    // Backward-compatible: v2.0 files (version == 200) are fully supported.
    //   - v2.0 header has no armatureCount; stringTableSize sits at byte 18.
    //   - v3.0 inserts armatureCount (uint16) at byte 18; stringTableSize moves
    //     to byte 20.  Total header size stays 64 bytes in both versions.
    //   - v2.0 mesh records have no armatureIndex field; v3.0 adds int16 after
    //     the flags byte.
    //   - v3.1 adds parentGroupBoneIndex (int16) to each armature record.
    // ==========================================================================
    parse(buffer, path, options = {}) {
      const merge  = options.merge === true;

      // ---- Input-type resolution -----------------------------------------------
      /**
       * parse() is called from three distinct paths, each delivering the file
       * content in a different shape:
       *
       *   1. BB "Open Model" / Ctrl+O:  autoParseJSON has already run, so
       *      {@code buffer} is the parsed JSON object  {strmodel_version, binary}.
       *
       *   2. Import action (readtype:'binary'):  {@code buffer} is a Uint8Array.
       *      New files start with '{' (JSON-wrapped); old raw STRM files start
       *      with the ASCII bytes S-T-R-M and are still fully supported.
       *
       *   3. load() forwarding:  {@code buffer} may be a plain string (BB5 read
       *      the file as text before handing it off).
       */
      let resolvedBuffer;

      if (buffer instanceof Uint8Array || buffer instanceof ArrayBuffer) {
        const u8 = buffer instanceof ArrayBuffer ? new Uint8Array(buffer) : buffer;
        // Raw STRM magic → old binary format (backward compat with pre-v3 exports)
        if (u8[0] === 0x53 && u8[1] === 0x54 && u8[2] === 0x52 && u8[3] === 0x4D) {
          resolvedBuffer = u8;
        } else {
          // New JSON-wrapped format read as binary bytes
          const json = JSON.parse(new TextDecoder().decode(u8));
          resolvedBuffer = base64ToUint8Array(json.binary);
        }
      } else if (buffer && typeof buffer === 'object' && buffer.strmodel_version) {
        // JSON object from BB's autoParseJSON  (Open Model / Ctrl+O path)
        resolvedBuffer = base64ToUint8Array(buffer.binary);
      } else if (typeof buffer === 'string') {
        // Raw string from load() or BB passing file text
        const json = JSON.parse(buffer);
        resolvedBuffer = base64ToUint8Array(json.binary);
      } else {
        throw new Error('[StrataToolKit] Unrecognised input type passed to parse()');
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

      // Skip reserved bytes (16 in v3.0, 18 in v2.0).
      const reservedCount = version >= 300 ? 16 : 18;
      for (let i = 0; i < reservedCount; i++) reader.readUInt8();

      // -- String table ---------------------------------------------------------
      const stringTable = [];
      for (let i = 0; i < stringCount; i++) stringTable.push(reader.readString());

      // -- Textures -------------------------------------------------------------
      /**
       * When merging into an existing project, look up each texture by name
       * before creating a new one.  This prevents duplicate texture slots when
       * the imported file shares textures with the current scene.
       */
      const textures   = [];
      const textureMap = new Map();

      for (let i = 0; i < textureCount; i++) {
        const nameIndex = reader.readUInt16();
        const width     = reader.readUInt16();
        const height    = reader.readUInt16();
        const texName   = stringTable[nameIndex];

        let texture = merge ? Texture.all.find(t => t.name === texName) : null;
        if (!texture) {
          texture = new Texture({ name: texName, width, height }).add(false);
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
        const bCount    = reader.readUInt16();
        const bones     = [];

        for (let j = 0; j < bCount; j++) {
          const bNameIndex = reader.readUInt16();
          const parentIdx  = reader.readInt16();
          const head       = reader.readVector3();
          const rotation   = reader.readVector3();
          const length     = reader.readFloat32();
          const bFlags     = reader.readUInt8();

          bones.push({
            name:            stringTable[bNameIndex],
            parentIndex:     parentIdx,
            head, rotation, length,
            hidden:          (bFlags & 1) !== 0,
            physicsSimulated:(bFlags & 2) !== 0
          });
        }

        armatureDefs.push({ name: stringTable[nameIndex], origin, parentGroupBoneIndex, bones });
      }

      // =========================================================================
      // Rebuild Blockbench scene
      // =========================================================================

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

    // ==========================================================================
    // load() — Called by Blockbench when a .strmodel is opened via File > Open
    // or the home-screen "Open Model" button.  Always creates a fresh project;
    // the merge path is handled exclusively by the import action.
    // ==========================================================================
    load(data, file) {
      newProject(format);
      /**
       * After autoParseJSON succeeds, BB passes the parsed JSON object here —
       * NOT a Uint8Array.  Converting it with new Uint8Array(obj) produced a
       * zero-length array (obj has no .length), causing parse() to get an empty
       * buffer and throw.
       *
       * parse() already has a full input-type resolver (Uint8Array, ArrayBuffer,
       * JSON object with strmodel_version, or raw string), so we pass data
       * through unchanged and let it handle every case.
       */
      this.parse(data, file.path, { merge: false });
      Canvas.updateAll();
    }
  }

  // ============================================================================
  // PLUGIN REGISTRATION
  // ============================================================================

  Plugin.register('strata_engine_tool_kit', {
    title:       'Strata Engine Tool Kit',
    author:      'SandyMandy',
    description: 'Adds format support for Strata Engine models and animations. Supports Group-bone rigs and BB5 Armature skinned meshes with bone physics flags.',
    icon:        'icon-objects',
    version:     STRATA_FORMAT_VERSION,
    variant:     'both',

    onload() {
      codec = new StrataCodec();

      format = new ModelFormat({
        id:              'strata_model_format',
        name:            'Strata Model',
        description:     'Binary model format for Strata Engine (v3.1)',
        icon:            'icon-objects',
        category:        'minecraft',
        target:          ['Modded Entity'],
        codec,
        meshes:          true,
        bone_rig:        true,
        centered_grid:   true,
        rotate_cubes:    true,
        stretch_cubes:   true,
        per_texture_uv_size: true
      });

      // ---- Model Export -------------------------------------------------------
      modelExportAction = new Action('export_strata_model', {
        name:        'Export Strata Model',
        icon:        'save',
        description: 'Export model to the Strata binary format (.strmodel)',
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
                namespace: { label: 'Namespace', value: 'strata' },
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
            type:       'Strata Model',
            extensions: ['strmodel'],
            name:       Project.name || 'model',
            content:    modelContent   // JSON string — no savetype needed
          });
        }
      });

      // ---- Model Import -------------------------------------------------------
      modelImportAction = new Action('import_strata_model', {
        name:        'Import Strata Model',
        icon:        'folder_open',
        description: 'Import model from the Strata binary format (.strmodel). Merges into the current project if a Strata Model is already open.',
        category:    'file',

        click() {
          Blockbench.import({
            extensions: ['strmodel'],
            type:       'Strata Model',
            readtype:   'binary'
          }, files => {
            files.forEach(file => {
              try {
                const buffer = new Uint8Array(file.content);

                /**
                 * Merge into the current project when a Strata Model is already
                 * open — elements are added to the existing scene and shared
                 * textures are reused.
                 * If any other format (or no project) is active, open a fresh
                 * Strata Model project instead.
                 */
                const merge = Format === format;
                if (!merge) newProject(format);

                codec.parse(buffer, file.path, { merge });
                Canvas.updateAll();

                Blockbench.showQuickMessage(
                  merge ? 'Strata model merged into current project'
                        : 'Strata model opened as new project'
                );
              } catch (err) {
                console.error('[StrataToolKit] Import error:', err);
                Blockbench.showMessageBox({
                  title:   'Import Error',
                  message: 'Failed to import model: ' + err.message
                });
              }
            });
          });
        }
      });

      MenuBar.addAction(modelExportAction, 'file.export');
      MenuBar.addAction(modelImportAction, 'file.import');

      console.log('[StrataToolKit] Strata Engine Tool Kit v3.1 loaded');
    },

    onunload() {
      codec.delete();
      format.delete();
      modelExportAction.delete();
      modelImportAction.delete();
    }
  });

})();