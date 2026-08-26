package engine.strata.api.data.schema;

import engine.strata.api.data.DataContainer;
import engine.strata.api.data.DataFormatException;
import engine.strata.api.data.DataList;
import engine.strata.api.data.DataType;
import engine.strata.api.registry.Identifier;
import engine.strata.api.version.Compatibility;
import engine.strata.api.version.FormatVersion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// ===============================================================
// DataSchema
// ===============================================================

/**
 * What an authored format says about itself: its fields, what each may hold, which are
 * required, and what an absent one falls back to.
 *
 * <pre>{@code
 * static final DataSchema TEXTURE = DataSchema.of("texture")
 *         .name("path")
 *         .whole("width", 0)
 *         .whole("height", 0)
 *         .flag("translucent", false)
 *         .build();
 *
 * static final DataSchema SKIN = DataSchema.of("skin")
 *         .version(AssetVersion.ENTITY_SKIN)
 *         .text("id", "")
 *         .map("textures", TEXTURE)
 *         .build();
 * }</pre>
 *
 * <h2>Three jobs, and the third is the one that pays</h2>
 *
 * <p><b>It validates</b>, collecting every problem in a file rather than stopping at the
 * first, because a file with four mistakes should be fixed once.
 *
 * <p><b>It normalises</b>, filling in fallbacks, so a reader asks for a field and gets one.
 * That is what removes the {@code has(k) ? get(k) : default} that used to appear at every
 * field of every loader &mdash; not the validation.
 *
 * <p><b>It describes itself.</b> Before this, what a {@code .strskin} could contain was
 * knowable only by reading the class that read it, so the documentation, the exporter and
 * the reader could disagree and nothing noticed. A schema is a thing Java can enumerate.
 *
 * <h2>Unknown keys are kept</h2>
 *
 * <p>A key the schema does not name is passed through rather than refused, for the same
 * reason a {@link DataContainer} preserves what it does not recognise: a file written for a
 * newer build should not be unreadable by an older one, and that is what
 * {@code format_version} exists to judge. A reader that wants to warn about a likely typo
 * asks {@link #unknown(DataContainer)}.
 */
public final class DataSchema {

    /** The field every versioned authored format carries. */
    public static final String VERSION_KEY = "format_version";

    private final String            name;
    private final List<DataField>   fields;
    private final FormatVersion     version;
    private final List<String>      versionKeys;

    private DataSchema(String name, List<DataField> fields, FormatVersion version,
                       List<String> versionKeys) {
        this.name        = name;
        this.fields      = List.copyOf(fields);
        this.version     = version;
        this.versionKeys = List.copyOf(versionKeys);
    }

    /**
     * @param name what this format is called in a message, such as {@code "skin"}.
     * @return a builder.
     */
    public static Builder of(String name) {
        return new Builder(name);
    }

    // ===============================================================
    // Description
    // ===============================================================

    /** @return what this format is called. */
    public String name() {
        return name;
    }

    /** @return the fields it declares, in declaration order. */
    public List<DataField> fields() {
        return fields;
    }

    /** @return the format version this schema checks, or {@code null} if it has none. */
    public FormatVersion version() {
        return version;
    }

    /**
     * @param data a container read against this schema.
     * @return the keys it holds that this schema does not name, in the order they appear.
     */
    public Set<String> unknown(DataContainer data) {
        Set<String> unknown = new LinkedHashSet<>(data.keys());
        versionKeys.forEach(unknown::remove);
        for (DataField field : fields) {
            unknown.remove(field.name());
        }
        unknown.removeIf(DataContainer::isReserved);
        return unknown;
    }

    // ===============================================================
    // Reading
    // ===============================================================

    /**
     * Checks a container against this schema and fills in what it leaves out.
     *
     * @param data   the container as read from the file.
     * @param source the file, quoted in any failure.
     * @return a container with every optional field present and every nested value read
     *         against its own schema.
     * @throws DataFormatException listing everything wrong with the file.
     */
    public DataContainer read(DataContainer data, String source) {
        List<String> problems = new ArrayList<>();
        DataContainer result = read(data, "", problems);
        if (!problems.isEmpty()) {
            throw new DataFormatException(source, problems);
        }
        return result;
    }

    private DataContainer read(DataContainer data, String path, List<String> problems) {
        DataContainer result = data.copy();

        if (version != null) {
            checkVersion(data, path, problems);
        }

        for (DataField field : fields) {
            String key = field.name();
            String at  = path.isEmpty() ? key : path + "." + key;

            if (!data.contains(key)) {
                if (field.required()) {
                    problems.add(at + ": required, and missing; expected "
                            + field.expectation());
                } else if (field.hasFallback()) {
                    putFallback(result, field);
                }
                continue;
            }

            Object value = readValue(data, field, at, problems);
            if (value != null) {
                replace(result, key, value);
            }
        }
        return result;
    }

    private void checkVersion(DataContainer data, String path, List<String> problems) {
        /*
         * An absent version means "written before the field existed, and current by
         * definition". Every asset shipped with the engine predates its own version field,
         * and refusing them would be refusing the only files there are.
         */
        String key = null;
        for (String candidate : versionKeys) {
            if (data.contains(candidate)) {
                key = candidate;
                break;
            }
        }
        if (key == null) {
            return;
        }
        if (!data.typeOf(key).isIntegral()) {
            problems.add(key + ": expected a whole number, found " + found(data, key));
            return;
        }
        int declared = data.getInt(key);
        Compatibility verdict = version.check(declared);
        if (!verdict.isReadable()) {
            problems.add(version.explain(declared, verdict));
        }
    }

    /**
     * @return the value to store, already normalised, or {@code null} when it was wrong
     *         (the problem is recorded) or needs no rewriting.
     */
    private Object readValue(DataContainer data, DataField field, String at,
                             List<String> problems) {
        String   key  = field.name();
        DataType type = data.typeOf(key);

        return switch (field.kind()) {
            case ANY -> null;
            case TEXT -> {
                require(type == DataType.STRING, field, at, data, problems);
                yield null;
            }
            case WHOLE -> {
                require(type.isIntegral(), field, at, data, problems);
                yield null;
            }
            case NUMBER -> {
                require(type.isIntegral() || type == DataType.DOUBLE || type == DataType.FLOAT,
                        field, at, data, problems);
                yield null;
            }
            case FLAG -> {
                require(type == DataType.BOOL, field, at, data, problems);
                yield null;
            }
            case NAME -> {
                if (require(type == DataType.STRING, field, at, data, problems)) {
                    checkIdentifier(data.getString(key), at, problems);
                }
                yield null;
            }
            case OBJECT -> {
                if (!require(type == DataType.COMPOUND, field, at, data, problems)) {
                    yield null;
                }
                yield field.nested().read(data.getCompound(key), at, problems);
            }
            case MAP -> {
                if (!require(type == DataType.COMPOUND, field, at, data, problems)) {
                    yield null;
                }
                yield readMap(data.getCompound(key), field, at, problems);
            }
            case LIST -> {
                if (!require(type == DataType.LIST, field, at, data, problems)) {
                    yield null;
                }
                yield readList(data.getList(key), field, at, problems);
            }
        };
    }

    private DataContainer readMap(DataContainer map, DataField field, String at,
                                  List<String> problems) {
        DataContainer result = map.copy();
        for (String key : map.keys()) {
            if (DataContainer.isReserved(key)) {
                continue;
            }
            String entryAt = at + "." + key;
            if (map.typeOf(key) != DataType.COMPOUND) {
                problems.add(entryAt + ": expected an object, found " + found(map, key));
                continue;
            }
            result.putCompound(key,
                    field.nested().read(map.getCompound(key), entryAt, problems));
        }
        return result;
    }

    private DataList readList(DataList list, DataField field, String at,
                              List<String> problems) {
        DataType expected = storageOf(field.elements());
        if (list.isEmpty()) {
            return list;
        }
        if (field.elements() == DataKind.OBJECT) {
            if (list.elementType() != DataType.COMPOUND) {
                problems.add(at + ": expected " + field.expectation() + ", found a list of "
                        + describe(list.elementType()));
                return list;
            }
            DataList result = DataList.of(DataType.COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                result.add(field.nested().read(
                        list.getCompound(i), at + "[" + i + "]", problems));
            }
            return result;
        }
        boolean ok = switch (field.elements()) {
            case NUMBER -> list.elementType().isIntegral()
                    || list.elementType() == DataType.DOUBLE
                    || list.elementType() == DataType.FLOAT;
            case WHOLE  -> list.elementType().isIntegral();
            case ANY    -> true;
            default     -> list.elementType() == expected;
        };
        if (!ok) {
            problems.add(at + ": expected " + field.expectation() + ", found a list of "
                    + describe(list.elementType()));
            return list;
        }
        if (field.elements() == DataKind.NAME) {
            for (int i = 0; i < list.size(); i++) {
                checkIdentifier(list.getString(i), at + "[" + i + "]", problems);
            }
        }
        return list;
    }

    // ===============================================================
    // Helpers
    // ===============================================================

    private static boolean require(boolean ok, DataField field, String at,
                                   DataContainer data, List<String> problems) {
        if (!ok) {
            problems.add(at + ": expected " + field.expectation() + ", found "
                    + found(data, field.name()));
        }
        return ok;
    }

    private static void checkIdentifier(String raw, String at, List<String> problems) {
        try {
            Identifier.of(raw);
        } catch (RuntimeException notAnIdentifier) {
            problems.add(at + ": '" + raw + "' is not an identifier; a name is written "
                    + "namespace:path");
        }
    }

    private static void putFallback(DataContainer into, DataField field) {
        Object fallback = field.fallback();
        switch (fallback) {
            case String text     -> into.putString(field.name(), text);
            case Integer whole   -> into.putInt(field.name(), whole);
            case Long whole      -> into.putLong(field.name(), whole);
            case Double decimal  -> into.putDouble(field.name(), decimal);
            case Boolean flag    -> into.putBoolean(field.name(), flag);
            case DataContainer c -> into.putCompound(field.name(), c.copy());
            case DataList list   -> into.putList(field.name(), list.copy());
            default -> throw new IllegalStateException(
                    "Field '" + field.name() + "' falls back to a "
                    + fallback.getClass().getSimpleName() + ", which a container cannot hold");
        }
    }

    private static void replace(DataContainer into, String key, Object value) {
        switch (value) {
            case DataContainer container -> into.putCompound(key, container);
            case DataList list           -> into.putList(key, list);
            default -> throw new IllegalStateException(
                    "Nothing but an object or a list is rewritten while reading");
        }
    }

    private static String found(DataContainer data, String key) {
        return describe(data.typeOf(key));
    }

    private static String describe(DataType type) {
        return switch (type) {
            case COMPOUND -> "an object";
            case LIST     -> "a list";
            case BOOL     -> "true or false";
            case STRING   -> "text";
            case BYTE, SHORT, INT, LONG -> "a whole number";
            case FLOAT, DOUBLE -> "a number";
            case BYTES    -> "a blob";
            case COLUMNS  -> "a column table";
            case END      -> "nothing";
        };
    }

    private static DataType storageOf(DataKind kind) {
        return switch (kind) {
            case TEXT, NAME -> DataType.STRING;
            case WHOLE      -> DataType.INT;
            case NUMBER     -> DataType.DOUBLE;
            case FLAG       -> DataType.BOOL;
            case OBJECT, MAP -> DataType.COMPOUND;
            case LIST       -> DataType.LIST;
            case ANY        -> DataType.END;
        };
    }

    // ===============================================================
    // Builder
    // ===============================================================

    /** Declares a schema, one field at a time, in the order an author would read them. */
    public static final class Builder {

        private final String                 name;
        private final Map<String, DataField> fields = new LinkedHashMap<>();
        private FormatVersion                version;
        private List<String>                 versionKeys = List.of(VERSION_KEY);

        private Builder(String name) {
            this.name = name;
        }

        /**
         * The format version this file carries under {@code format_version}.
         *
         * @param format   the declared format.
         * @param formerly other spellings of the key, still read. A format that renamed
         *                 its version field has files in the world carrying the old name,
         *                 and re-exporting them is not something an engine gets to demand.
         */
        public Builder version(FormatVersion format, String... formerly) {
            this.version = format;
            this.versionKeys = new ArrayList<>();
            this.versionKeys.add(VERSION_KEY);
            this.versionKeys.addAll(List.of(formerly));
            return this;
        }

        /** Required text. */
        public Builder text(String field) {
            return add(field, DataKind.TEXT, true, null, null, null);
        }

        /** Text, or {@code fallback} when absent. */
        public Builder text(String field, String fallback) {
            return add(field, DataKind.TEXT, false, fallback, null, null);
        }

        /** A required identifier. */
        public Builder name(String field) {
            return add(field, DataKind.NAME, true, null, null, null);
        }

        /** An identifier, or {@code fallback} when absent. */
        public Builder name(String field, String fallback) {
            return add(field, DataKind.NAME, false, fallback, null, null);
        }

        /** A required whole number. */
        public Builder whole(String field) {
            return add(field, DataKind.WHOLE, true, null, null, null);
        }

        /** A whole number, or {@code fallback} when absent. */
        public Builder whole(String field, int fallback) {
            return add(field, DataKind.WHOLE, false, fallback, null, null);
        }

        /** A required number. */
        public Builder number(String field) {
            return add(field, DataKind.NUMBER, true, null, null, null);
        }

        /** A number, or {@code fallback} when absent. */
        public Builder number(String field, double fallback) {
            return add(field, DataKind.NUMBER, false, fallback, null, null);
        }

        /** A required flag. */
        public Builder flag(String field) {
            return add(field, DataKind.FLAG, true, null, null, null);
        }

        /** A flag, or {@code fallback} when absent. */
        public Builder flag(String field, boolean fallback) {
            return add(field, DataKind.FLAG, false, fallback, null, null);
        }

        /**
         * Text that may be absent, with nothing to put in its place.
         *
         * <p>The distinction from {@code text(field, fallback)} is real: a fallback says
         * what an absent field means, and some fields have no such answer. A reader asks
         * {@code contains} for these, and only for these.
         */
        public Builder optionalText(String field) {
            return add(field, DataKind.TEXT, false, null, null, null);
        }

        /** An identifier that may be absent, with nothing to put in its place. */
        public Builder optionalName(String field) {
            return add(field, DataKind.NAME, false, null, null, null);
        }

        /** A whole number that may be absent, with nothing to put in its place. */
        public Builder optionalWhole(String field) {
            return add(field, DataKind.WHOLE, false, null, null, null);
        }

        /** A number that may be absent, with nothing to put in its place. */
        public Builder optionalNumber(String field) {
            return add(field, DataKind.NUMBER, false, null, null, null);
        }

        /** A flag that may be absent, with nothing to put in its place. */
        public Builder optionalFlag(String field) {
            return add(field, DataKind.FLAG, false, null, null, null);
        }

        /** A required nested object, read against {@code schema}. */
        public Builder object(String field, DataSchema schema) {
            return add(field, DataKind.OBJECT, true, null, schema, null);
        }

        /** A nested object that may be absent entirely. */
        public Builder optionalObject(String field, DataSchema schema) {
            return add(field, DataKind.OBJECT, false, null, schema, null);
        }

        /** A required object of author-named entries, each read against {@code schema}. */
        public Builder map(String field, DataSchema schema) {
            return add(field, DataKind.MAP, true, null, schema, null);
        }

        /** An object of author-named entries that may be absent entirely. */
        public Builder optionalMap(String field, DataSchema schema) {
            return add(field, DataKind.MAP, false, null, schema, null);
        }

        /** A required list of one kind of value. */
        public Builder list(String field, DataKind elements) {
            return add(field, DataKind.LIST, true, null, null, elements);
        }

        /** A list of one kind of value, which may be absent entirely. */
        public Builder optionalList(String field, DataKind elements) {
            return add(field, DataKind.LIST, false, null, null, elements);
        }

        /** A required list of objects, each read against {@code schema}. */
        public Builder list(String field, DataSchema schema) {
            return add(field, DataKind.LIST, true, null, schema, DataKind.OBJECT);
        }

        /** A list of objects that may be absent entirely. */
        public Builder optionalList(String field, DataSchema schema) {
            return add(field, DataKind.LIST, false, null, schema, DataKind.OBJECT);
        }

        /**
         * A field the engine carries but does not read: an author's own block, or one a
         * later revision will give meaning to.
         */
        public Builder any(String field) {
            return add(field, DataKind.ANY, false, null, null, null);
        }

        /** @return the finished schema. */
        public DataSchema build() {
            return new DataSchema(name, new ArrayList<>(fields.values()), version, versionKeys);
        }

        private Builder add(String field, DataKind kind, boolean required, Object fallback,
                            DataSchema nested, DataKind elements) {
            if (elements == DataKind.OBJECT && nested == null) {
                throw new IllegalArgumentException(
                        "'" + field + "' is a list of objects, so it needs the schema its "
                        + "elements are read against: list(field, schema)");
            }
            if (versionKeys.contains(field)) {
                throw new IllegalArgumentException(
                        "'" + field + "' is declared with version(FormatVersion), not as a "
                        + "field, so one schema cannot describe it two ways");
            }
            if (fields.containsKey(field)) {
                throw new IllegalArgumentException(
                        "Schema '" + name + "' declares '" + field + "' twice");
            }
            fields.put(field,
                    new DataField(field, kind, required, fallback, nested, elements));
            return this;
        }
    }

    @Override
    public String toString() {
        return "DataSchema{" + name + ": "
                + String.join(", ", fields.stream().map(DataField::name).toList()) + "}";
    }

    /** @return the field named, or {@code null} if this schema does not declare one. */
    public DataField field(String fieldName) {
        for (DataField field : fields) {
            if (field.name().equals(fieldName)) {
                return field;
            }
        }
        return null;
    }

    /** @return every field name, for enumeration. */
    public Set<String> fieldNames() {
        Set<String> names = new LinkedHashSet<>();
        for (DataField field : fields) {
            names.add(field.name());
        }
        return Collections.unmodifiableSet(names);
    }
}
