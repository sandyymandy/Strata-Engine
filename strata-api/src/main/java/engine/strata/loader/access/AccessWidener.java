package engine.strata.loader.access;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.util.StrataLogger;
import org.apache.logging.log4j.Logger;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

// ===============================================================
// AccessWidener
// ===============================================================

/**
 * Opens a class, method or field an addon needs to reach, without a mixin.
 *
 * <p>A mixin is a scalpel for changing <em>behaviour</em>. Wanting to read one private
 * field is not that, and expressing it as an injector means an accessor mixin, a synthetic
 * interface and a cast, all to say "let me see this". A widener says it directly:
 *
 * <pre>
 * accessWidener v1 named
 *
 * accessible  class   engine/strata/common/world/World
 * accessible  method  engine/strata/common/world/World  tickEntities  ()V
 * mutable     field   engine/strata/common/world/World  seed          J
 * </pre>
 *
 * <p>Three verbs, because access has three separable questions:
 * <ul>
 *   <li><b>accessible</b> &mdash; may be named from outside its package. Widening a member
 *       widens its owner too, since a public method on a package-private class is still
 *       out of reach.</li>
 *   <li><b>extendable</b> &mdash; may be subclassed or overridden: drops {@code final} and
 *       lifts a private method to protected.</li>
 *   <li><b>mutable</b> &mdash; a field that may be written: drops {@code final}.</li>
 * </ul>
 *
 * <p>Widening is applied as a class loads, before the Mixin transformer runs, so a mixin
 * targeting a member sees the access this file asked for rather than the one the source
 * declared.
 *
 * <p>There is no remapping here and there never will be: the engine is its own source, so
 * the namespace in the header is read, checked to be one this build understands, and
 * otherwise ignored.
 */
public final class AccessWidener {

    private static final Logger LOG = StrataLogger.get(AccessWidener.class);

    private static final String HEADER    = "accessWidener";
    private static final String NAMESPACE = "named";

    private static final int VISIBILITY =
            Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED | Opcodes.ACC_PRIVATE;

    /** What a rule asks for, in the order it widens. */
    private enum Access {
        /** Reachable from outside its package. */
        ACCESSIBLE,
        /** Subclassable, or overridable. */
        EXTENDABLE,
        /** Writable. */
        MUTABLE
    }

    /**
     * A member, by the only three things that identify one: its owner, its name and its
     * descriptor. A class rule uses the owner alone.
     */
    private record Member(String owner, String name, String descriptor) {
    }

    private final Map<String, Set<Access>> classes = new HashMap<>();
    private final Map<Member, Set<Access>> methods = new HashMap<>();
    private final Map<Member, Set<Access>> fields  = new HashMap<>();

    // ===============================================================
    // Reading
    // ===============================================================

    /**
     * Reads one {@code .accesswidener} file into this widener, merging it with whatever
     * has already been read. Several plugins may each ship one, and a class is widened by
     * the union of what they ask for.
     *
     * @param reader an open reader over the file.
     * @param source the file's name, for failure messages.
     * @throws StrataBootException if the file is malformed.
     */
    public void read(Reader reader, String source) {
        try (BufferedReader lines = new BufferedReader(reader)) {
            String header = lines.readLine();
            requireHeader(header, source);

            String line;
            int number = 1;
            while ((line = lines.readLine()) != null) {
                number++;
                String stripped = strip(line);
                if (stripped.isEmpty()) {
                    continue;
                }
                readRule(stripped.split("\\s+"), source, number);
            }
        } catch (IOException e) {
            throw new StrataBootException(
                "Failed reading access widener '" + source + "'.", e);
        }
    }

    private void requireHeader(String header, String source) {
        String[] parts = header == null ? new String[0] : strip(header).split("\\s+");
        if (parts.length < 3 || !HEADER.equals(parts[0])) {
            throw new StrataBootException(
                "'" + source + "' does not begin with an access widener header. The first "
                + "line must read: " + HEADER + " v1 " + NAMESPACE);
        }
        if (!NAMESPACE.equals(parts[2])) {
            throw new StrataBootException(
                "Access widener '" + source + "' is written against the '" + parts[2]
                + "' namespace. The engine is its own source and has no other naming, so "
                + "only '" + NAMESPACE + "' can be applied.");
        }
    }

    private void readRule(String[] parts, String source, int line) {
        String where = "'" + source + "' line " + line;
        if (parts.length < 3) {
            throw new StrataBootException(
                where + " is not a rule. A rule reads: <accessible|extendable|mutable> "
                + "<class|method|field> <owner> [name descriptor]");
        }

        Access access = accessOf(parts[0], where);
        String kind   = parts[1];
        String owner  = parts[2].replace('/', '.');

        switch (kind) {
            case "class" -> classes.computeIfAbsent(owner, k -> newAccessSet()).add(access);
            case "method", "field" -> {
                if (parts.length < 5) {
                    throw new StrataBootException(
                        where + " widens a " + kind + " but names no descriptor. A member "
                        + "rule reads: " + parts[0] + " " + kind + " " + parts[2]
                        + " <name> <descriptor>");
                }
                Member member = new Member(owner, parts[3], parts[4]);
                Map<Member, Set<Access>> into = kind.equals("method") ? methods : fields;
                into.computeIfAbsent(member, k -> newAccessSet()).add(access);
                /*
                 * A public method on a package-private class is still out of reach, so a
                 * member rule carries its owner with it. Fabric does the same, and an
                 * addon that had to say both would simply always say both.
                 */
                classes.computeIfAbsent(owner, k -> newAccessSet()).add(Access.ACCESSIBLE);
            }
            default -> throw new StrataBootException(
                where + " widens '" + kind + "', which is not a class, a method or a field.");
        }
    }

    private static Access accessOf(String verb, String where) {
        return switch (verb) {
            case "accessible" -> Access.ACCESSIBLE;
            case "extendable" -> Access.EXTENDABLE;
            case "mutable"    -> Access.MUTABLE;
            default -> throw new StrataBootException(
                where + " begins with '" + verb + "'. A rule begins with accessible, "
                + "extendable or mutable.");
        };
    }

    private static Set<Access> newAccessSet() {
        return new HashSet<>();
    }

    private static String strip(String line) {
        int comment = line.indexOf('#');
        return (comment < 0 ? line : line.substring(0, comment)).trim();
    }

    // ===============================================================
    // Applying
    // ===============================================================

    /** @return {@code true} if anything at all was declared. */
    public boolean isEmpty() {
        return classes.isEmpty();
    }

    /** @return {@code true} if any rule names this class. */
    public boolean covers(String className) {
        return classes.containsKey(className);
    }

    /**
     * Rewrites a class's access flags to what the rules ask for.
     *
     * @param className the binary class name.
     * @param bytes     the class as read.
     * @return the rewritten class, or {@code bytes} unchanged if no rule names it.
     */
    public byte[] apply(String className, byte[] bytes) {
        if (!covers(className)) {
            return bytes;
        }
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new Widener(writer, className), 0);
        LOG.debug("Widened {}", className);
        return writer.toByteArray();
    }

    /**
     * Raises one access value.
     *
     * <p>Widening only ever loosens: a rule that would restrict a member is a rule that
     * did nothing, since some other file - or the source itself - already asked for more.
     */
    private static int widen(int access, Set<AccessWidener.Access> asked, boolean method) {
        int result = access;
        if (asked.contains(Access.ACCESSIBLE)) {
            result = makePublic(result);
        }
        if (asked.contains(Access.EXTENDABLE)) {
            result &= ~Opcodes.ACC_FINAL;
            if (method && (result & Opcodes.ACC_PRIVATE) != 0) {
                result = (result & ~VISIBILITY) | Opcodes.ACC_PROTECTED;
            }
        }
        if (asked.contains(Access.MUTABLE)) {
            result &= ~Opcodes.ACC_FINAL;
        }
        return result;
    }

    private static int makePublic(int access) {
        return (access & ~VISIBILITY) | Opcodes.ACC_PUBLIC;
    }

    /**
     * Applies the rules for one class as it is visited. Nothing but access flags changes,
     * which is why the writer needs no frame computation: the code is untouched.
     */
    private final class Widener extends ClassVisitor {

        private final String className;

        private Widener(ClassVisitor next, String className) {
            super(Opcodes.ASM9, next);
            this.className = className;
        }

        @Override
        public void visit(int version, int access, String name, String signature,
                          String superName, String[] interfaces) {
            Set<Access> asked = classes.getOrDefault(className, Set.of());
            super.visit(version, widen(access, asked, false),
                    name, signature, superName, interfaces);
        }

        /**
         * A nested class carries its own access a second time, on the outer class's
         * {@code InnerClasses} entry, and a JVM that finds the two disagreeing rejects
         * the class. Widening one without the other is therefore not a partial fix but a
         * broken class file.
         */
        @Override
        public void visitInnerClass(String name, String outerName, String innerName, int access) {
            String nested = name.replace('/', '.');
            Set<Access> asked = classes.getOrDefault(nested, Set.of());
            super.visitInnerClass(name, outerName, innerName, widen(access, asked, false));
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor,
                                         String signature, String[] exceptions) {
            Set<Access> asked = methods.getOrDefault(
                    new Member(className, name, descriptor), Set.of());
            return super.visitMethod(widen(access, asked, true),
                    name, descriptor, signature, exceptions);
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor,
                                       String signature, Object value) {
            Set<Access> asked = fields.getOrDefault(
                    new Member(className, name, descriptor), Set.of());
            return super.visitField(widen(access, asked, false),
                    name, descriptor, signature, value);
        }
    }
}
