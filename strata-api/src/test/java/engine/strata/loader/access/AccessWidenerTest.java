package engine.strata.loader.access;

import engine.strata.loader.StrataBootException;
import engine.strata.loader.classloader.KnotClassLoader;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opening a class an addon needs to reach, without a mixin.
 *
 * <p>The subject is {@code probe.Restricted}, which keeps everything to itself:
 * package-private, final, with a private final field and a private method. Each test
 * builds its own Knot loader over the probe jar, so the widened and unwidened forms of the
 * same class can be compared in one JVM.
 *
 * <p>Modifiers are what is asserted, never reachability: reflection can read a private
 * member regardless, so a test that called {@code setAccessible} would pass whether or not
 * anything had been widened.
 */
class AccessWidenerTest {

    private static final String TARGET = "probe.Restricted";

    private static Path probeJar() {
        Path jar = Path.of(System.getProperty("strata.test.mixinProbeJar"));
        assertTrue(Files.exists(jar), "Mixin probe jar is missing: " + jar);
        return jar;
    }

    private static KnotClassLoader knot(boolean widened) throws Exception {
        KnotClassLoader knot = new KnotClassLoader(AccessWidenerTest.class.getClassLoader());
        knot.addJar(probeJar());
        if (widened) {
            AccessWidener widener = new AccessWidener();
            try (InputStream in = knot.getResourceAsStream("probe.accesswidener")) {
                widener.read(new InputStreamReader(in, StandardCharsets.UTF_8),
                        "probe.accesswidener");
            }
            knot.setAccessWidener(widener);
        }
        return knot;
    }

    // ===============================================================
    // What widening does
    // ===============================================================

    @Test
    void aClosedClassStaysClosedWhenNothingWidensIt() throws Exception {
        Class<?> closed = knot(false).loadClass(TARGET);

        assertFalse(Modifier.isPublic(closed.getModifiers()));
        assertTrue(Modifier.isFinal(closed.getModifiers()));
        assertFalse(Modifier.isPublic(closed.getDeclaredMethod("limit").getModifiers()));

        Field field = closed.getDeclaredField("limit");
        assertFalse(Modifier.isPublic(field.getModifiers()));
        assertTrue(Modifier.isFinal(field.getModifiers()));
    }

    @Test
    void extendableDropsFinalAndOpensTheClass() throws Exception {
        Class<?> opened = knot(true).loadClass(TARGET);

        assertTrue(Modifier.isPublic(opened.getModifiers()),
                "a member rule widens its owner too; a public method on a "
                        + "package-private class is still out of reach");
        assertFalse(Modifier.isFinal(opened.getModifiers()));
    }

    @Test
    void accessibleOpensAMethodAndAField() throws Exception {
        Class<?> opened = knot(true).loadClass(TARGET);

        Method method = opened.getDeclaredMethod("limit");
        assertTrue(Modifier.isPublic(method.getModifiers()));

        Field field = opened.getDeclaredField("limit");
        assertTrue(Modifier.isPublic(field.getModifiers()));
    }

    @Test
    void mutableDropsFinalFromAField() throws Exception {
        Field field = knot(true).loadClass(TARGET).getDeclaredField("limit");

        assertFalse(Modifier.isFinal(field.getModifiers()),
                "a field asked to be mutable is still final, so writing it would throw");
    }

    @Test
    void aClassNothingNamesIsLeftExactlyAsItWas() throws Exception {
        /*
         * The bytes must come back identical rather than merely equivalent: every class
         * loaded by the engine passes through here, and a rewrite of everything to change
         * nothing is a cost paid on every class for the benefit of none.
         */
        AccessWidener widener = new AccessWidener();
        widener.read(new StringReader("""
                accessWidener v1 named
                accessible class probe/Target
                """), "test.accesswidener");

        byte[] bytes = { 1, 2, 3 };
        assertTrue(bytes == widener.apply("probe.Untouched", bytes),
                "an untouched class was copied anyway");
    }

    // ===============================================================
    // A malformed file names itself
    // ===============================================================

    private static StrataBootException refused(String contents) {
        return assertThrows(StrataBootException.class,
                () -> new AccessWidener().read(new StringReader(contents), "bad.accesswidener"));
    }

    @Test
    void aFileWithoutTheHeaderIsRefused() {
        assertTrue(refused("accessible class probe/Target\n")
                .getMessage().contains("must read"));
    }

    @Test
    void aNamespaceTheEngineHasNoNamingForIsRefused() {
        StrataBootException thrown = refused("accessWidener v1 intermediary\n");

        assertTrue(thrown.getMessage().contains("intermediary"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("its own source"), thrown.getMessage());
    }

    @Test
    void anUnknownVerbNamesTheLine() {
        StrataBootException thrown = refused("""
                accessWidener v1 named
                accessible class probe/Target
                unlock class probe/Target
                """);

        assertTrue(thrown.getMessage().contains("line 3"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("unlock"), thrown.getMessage());
    }

    @Test
    void aMemberRuleWithoutADescriptorSaysWhatItShouldHaveSaid() {
        StrataBootException thrown = refused("""
                accessWidener v1 named
                accessible method probe/Target greet
                """);

        assertTrue(thrown.getMessage().contains("<name> <descriptor>"), thrown.getMessage());
    }

    @Test
    void commentsAndBlankLinesAreIgnored() {
        AccessWidener widener = new AccessWidener();
        widener.read(new StringReader("""
                accessWidener v1 named

                # nothing to see here
                accessible class probe/Target   # not even here
                """), "test.accesswidener");

        assertTrue(widener.covers("probe.Target"));
        assertFalse(widener.covers("probe.Other"));
    }
}
