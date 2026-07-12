package engine.strata.core.world.block.model;

import engine.strata.api.registry.Identifier;
import engine.strata.core.world.block.FaceMaterial;
import org.joml.Vector3f;

import java.util.*;

// ===============================================================
// BlockModel
// ===============================================================

/**
 * A parsed block model: cuboid geometry ({@link Element}s) plus a resolved
 * material per texture variable.
 *
 * <h3>Material variable system</h3>
 * The {@code "textures"} key in a model JSON now declares full PBR
 * <em>materials</em> rather than plain texture identifiers. Each variable
 * maps to a {@link FaceMaterial} carrying an albedo texture plus optional
 * roughness, metallic, normal, AO, and emissive channels:
 *
 * <pre>
 * "textures": {
 *   "top": {
 *     "albedo": "strata:textures/blocks/grass_top",
 *     "roughness": 0.3,
 *     "normals": "strata:textures/blocks/grass_top_n"
 *   }
 * }
 * </pre>
 *
 * Archetype / parent models that use the legacy plain-string format
 * ({@code "all": "strata:textures/blocks/stone"}) are still supported;
 * they produce a {@link FaceMaterial} with that string as albedo and all
 * PBR channels set to zero.
 *
 * <h3>Aliases</h3>
 * {@code "particle": "#top"} is an alias: it inherits the material bound to
 * {@code "top"}.
 *
 * <h3>Inheritance</h3>
 * {@link #mergeWithParent(BlockModel)} merges a child model over its parent
 * (child values win). {@link #resolveMaterials()} collapses all alias chains
 * and fills each {@link FaceData} with a concrete {@link FaceMaterial}.
 */
public class BlockModel {

    private final Identifier id;
    private final Identifier parentId;
    private final List<Element> elements;

    /**
     * Direct variable→material mappings resolved from either the inline
     * {@code "textures"} block (legacy) or from a loaded {@code .strmat} file.
     */
    private final Map<String, FaceMaterial> materials;

    /**
     * Variable→variable alias mappings (e.g. {@code "particle" → "#all"}).
     */
    private final Map<String, String> materialAliases;

    /**
     * Identifier of the {@code .strmat} file to load material variables from,
     * e.g. {@code strata:materials/blocks/grass}. Null when materials are
     * declared inline or inherited entirely from a parent.
     */
    private final Identifier materialsRef;

    private final boolean isResolved;

    // ===============================================================
    // Construction
    // ===============================================================

    public BlockModel(Identifier id, Identifier parentId,
                      List<Element> elements,
                      Map<String, FaceMaterial> materials,
                      Map<String, String> materialAliases,
                      Identifier materialsRef,
                      boolean isResolved) {
        this.id             = id;
        this.parentId       = parentId;
        this.elements       = elements;
        this.materials      = materials;
        this.materialAliases = materialAliases;
        this.materialsRef   = materialsRef;
        this.isResolved     = isResolved;
    }

    // ===============================================================
    // Resolution
    // ===============================================================

    /**
     * Resolves all material variable chains and bakes the result into each
     * {@link FaceData}. Returns a new, fully-resolved {@link BlockModel}.
     *
     * <p>Call this after {@link #mergeWithParent(BlockModel)} so the full
     * ancestor chain has been flattened before resolution begins.
     */
    public BlockModel resolveMaterials() {
        Map<String, FaceMaterial> resolved = new HashMap<>(materials);
        for (String key : materialAliases.keySet()) {
            FaceMaterial mat = resolveAlias(key, materials, materialAliases, 0);
            if (mat != null) resolved.put(key, mat);
        }
        List<Element> resolvedElements = new ArrayList<>();
        for (Element element : elements) {
            resolvedElements.add(element.resolveMaterials(resolved));
        }
        return new BlockModel(id, null, resolvedElements, resolved,
                Collections.emptyMap(), null, true);
    }

    private static FaceMaterial resolveAlias(String key,
                                              Map<String, FaceMaterial> direct,
                                              Map<String, String> aliases,
                                              int depth) {
        if (depth > 16) return null;
        FaceMaterial mat = direct.get(key);
        if (mat != null) return mat;
        String alias = aliases.get(key);
        if (alias == null) return null;
        String target = alias.startsWith("#") ? alias.substring(1) : alias;
        return resolveAlias(target, direct, aliases, depth + 1);
    }

    /**
     * Merges this model with its parent. Child values always win.
     * The child's {@link #materialsRef} takes priority; the parent's is used as
     * a fallback so leaf models that only declare a ref inherit the parent's
     * geometry without losing their own materials reference.
     */
    public BlockModel mergeWithParent(BlockModel parent) {
        List<Element> mergedElements = elements.isEmpty() ? parent.elements : elements;
        Map<String, FaceMaterial> mergedMaterials = new HashMap<>(parent.materials);
        mergedMaterials.putAll(this.materials);
        Map<String, String> mergedAliases = new HashMap<>(parent.materialAliases);
        mergedAliases.putAll(this.materialAliases);
        // Child ref wins; fall back to parent ref if child has none
        Identifier mergedRef = this.materialsRef != null ? this.materialsRef : parent.materialsRef;
        return new BlockModel(id, null, mergedElements, mergedMaterials,
                mergedAliases, mergedRef, false);
    }

    // ===============================================================
    // Accessors
    // ===============================================================

    public Identifier            getId()              { return id; }
    public Identifier            getParentId()        { return parentId; }
    public List<Element>         getElements()        { return elements; }
    public Map<String, FaceMaterial> getMaterials()   { return materials; }
    public Map<String, String>   getMaterialAliases() { return materialAliases; }
    /** @return the {@code .strmat} reference identifier, or {@code null} if none. */
    public Identifier            getMaterialsRef()    { return materialsRef; }
    public boolean               isResolved()         { return isResolved; }
    public boolean               hasParent()          { return parentId != null; }

    // ===============================================================
    // Element
    // ===============================================================

    /**
     * A single cuboid element with a material per face.
     *
     * @param from the start corner in 0–16 model space.
     * @param to   the end corner in 0–16 model space.
     */
    public static class Element {

        private final Vector3f from;
        private final Vector3f to;
        private final Map<Face, FaceData> faces;

        public Element(Vector3f from, Vector3f to, Map<Face, FaceData> faces) {
            this.from  = from;
            this.to    = to;
            this.faces = faces;
        }

        public Element resolveMaterials(Map<String, FaceMaterial> resolved) {
            Map<Face, FaceData> resolvedFaces = new EnumMap<>(Face.class);
            for (Map.Entry<Face, FaceData> entry : faces.entrySet()) {
                resolvedFaces.put(entry.getKey(),
                        entry.getValue().resolveMaterial(resolved));
            }
            return new Element(from, to, resolvedFaces);
        }

        public Vector3f            getFrom()  { return from; }
        public Vector3f            getTo()    { return to; }
        public Map<Face, FaceData> getFaces() { return faces; }
    }

    // ===============================================================
    // FaceData
    // ===============================================================

    /**
     * Per-face geometry metadata. Holds either an unresolved variable name
     * (before resolution) or a fully-resolved {@link FaceMaterial}.
     */
    public static class FaceData {

        /** Unresolved variable name from JSON, e.g. {@code "#all"}. Null once resolved. */
        private final String materialVariable;

        /** Resolved PBR material. Null until {@link #resolveMaterial} is called. */
        private final FaceMaterial material;

        private final Face    cullface;
        private final int     rotation;
        private final float[] uv;

        public FaceData(String materialVariable, FaceMaterial material,
                        Face cullface, int rotation, float[] uv) {
            this.materialVariable = materialVariable;
            this.material         = material;
            this.cullface         = cullface;
            this.rotation         = rotation;
            this.uv               = uv;
        }

        public FaceData resolveMaterial(Map<String, FaceMaterial> resolved) {
            if (material != null) return this;
            if (materialVariable == null) return this;

            String varName = materialVariable.startsWith("#")
                    ? materialVariable.substring(1)
                    : materialVariable;

            FaceMaterial mat = resolved.get(varName);
            if (mat == null) return this;

            return new FaceData(null, mat, cullface, rotation, uv);
        }

        /**
         * UV in normalised 0→1 space; auto-generated from element bounds when
         * no explicit UV was declared in JSON.
         */
        public float[] getUvNormalized(Element element, Face face) {
            if (uv != null) {
                return new float[]{ uv[0]/16f, uv[1]/16f, uv[2]/16f, uv[3]/16f };
            }
            return autoUV(element, face);
        }

        private float[] autoUV(Element element, Face face) {
            float fx = element.getFrom().x, fy = element.getFrom().y, fz = element.getFrom().z;
            float tx = element.getTo().x,   ty = element.getTo().y,   tz = element.getTo().z;
            return switch (face) {
                case DOWN  -> new float[]{ fx/16f, fz/16f, tx/16f, tz/16f };
                case UP    -> new float[]{ fx/16f, fz/16f, tx/16f, tz/16f };
                case NORTH -> new float[]{ (16f-tx)/16f, (16f-ty)/16f, (16f-fx)/16f, (16f-fy)/16f };
                case SOUTH -> new float[]{ fx/16f, (16f-ty)/16f, tx/16f, (16f-fy)/16f };
                case WEST  -> new float[]{ fz/16f, (16f-ty)/16f, tz/16f, (16f-fy)/16f };
                case EAST  -> new float[]{ (16f-tz)/16f, (16f-ty)/16f, (16f-fz)/16f, (16f-fy)/16f };
            };
        }

        public String      getMaterialVariable() { return materialVariable; }
        public FaceMaterial getMaterial()        { return material; }
        public Face        getCullface()         { return cullface; }
        public boolean     shouldCull()          { return cullface != null; }
        public int         getRotation()         { return rotation; }
        public float[]     getUv()               { return uv; }
        public boolean     hasCustomUV()         { return uv != null; }
        public boolean     isResolved()          { return material != null; }
    }

    // ===============================================================
    // Face enum
    // ===============================================================

    public enum Face {
        DOWN ("down"),
        UP   ("up"),
        NORTH("north"),
        SOUTH("south"),
        WEST ("west"),
        EAST ("east");

        private final String jsonName;
        Face(String jsonName) { this.jsonName = jsonName; }

        public String getJsonName() { return jsonName; }

        public static Face fromString(String s) {
            for (Face f : values()) {
                if (f.jsonName.equalsIgnoreCase(s)) return f;
            }
            return null;
        }
    }

    // ===============================================================
    // Builder
    // ===============================================================

    public static Builder builder() { return new Builder(); }

    public static class Builder {

        private Identifier id;
        private Identifier parentId;
        private final List<Element>             elements       = new ArrayList<>();
        private final Map<String, FaceMaterial> materials      = new HashMap<>();
        private final Map<String, String>       materialAliases = new HashMap<>();
        private Identifier materialsRef;

        public Builder id(Identifier id)           { this.id       = id;       return this; }
        public Builder parent(Identifier parentId) { this.parentId = parentId; return this; }
        public Builder addElement(Element element) { elements.add(element);    return this; }

        /** Binds a variable name to a fully-specified PBR material. */
        public Builder material(String name, FaceMaterial mat) {
            materials.put(name, mat);
            return this;
        }

        /**
         * Sets the {@code .strmat} file reference. The loader will resolve this
         * after constructing the raw model and inject the resulting material map.
         */
        public Builder materialsRef(Identifier ref) {
            this.materialsRef = ref;
            return this;
        }

        /**
         * Adds a raw texture entry from JSON (legacy plain-string or alias format).
         * A {@code "#variable"} value is stored as an alias; a plain string is a
         * legacy albedo-only material (all PBR channels at builder defaults).
         */
        public Builder materialRaw(String name, String raw) {
            if (raw.startsWith("#")) {
                materialAliases.put(name, raw);
            } else {
                Identifier albedo = Identifier.of(raw);
                materials.put(name, new FaceMaterial.Builder(albedo).build());
            }
            return this;
        }

        /** Adds a variable alias (value is a {@code "#varname"} reference). */
        public Builder materialAlias(String name, String ref) {
            materialAliases.put(name, ref);
            return this;
        }

        public BlockModel build() {
            return new BlockModel(id, parentId, elements, materials,
                    materialAliases, materialsRef, false);
        }
    }
}
