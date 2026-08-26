package engine.helios.rendering.rendering.shader;

import engine.strata.api.registry.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// ===============================================================
// ShaderCompileTest
// ===============================================================

/**
 * Every shipped shader compiles.
 *
 * <p>Shaders are compiled lazily, at pipeline build, on a machine with a device.
 * A stage with a syntax error therefore costs a full client launch to discover
 * and reports as a failed pipeline rather than as the typo it is. {@code shaderc}
 * needs no device, so the compile is worth doing here instead.
 *
 * <p>This says nothing about whether a shader is <em>correct</em> &mdash; a
 * descriptor set bound at the wrong index compiles perfectly. It is the cheap
 * half of the check.
 */
final class ShaderCompileTest {

    @Test
    void everyShippedShaderCompiles(@TempDir Path cache) throws IOException, URISyntaxException {
        List<Path> shaders = shippedShaders();
        assertFalse(shaders.isEmpty(), "the shader tree is on the test classpath");

        ShaderCompilerCache compiler = new ShaderCompilerCache(cache);
        for (Path shader : shaders) {
            String name = shader.getFileName().toString();
            ShaderStage stage = stageOf(name);
            if (stage == null) {
                continue;
            }
            String source = Files.readString(shader, StandardCharsets.UTF_8);
            ByteBuffer spirv = compiler.getOrCompile(
                    Identifier.of("strata", name.substring(0, name.lastIndexOf('.'))),
                    stage, source);
            assertTrue(spirv.remaining() > 0, name + " produced no SPIR-V");
        }
    }

    private static ShaderStage stageOf(String fileName) {
        for (ShaderStage stage : ShaderStage.values()) {
            if (fileName.endsWith(stage.suffix())) {
                return stage;
            }
        }
        return null;
    }

    /**
     * The shader tree as the build exploded it onto the classpath, so a stage
     * added to {@code resources/shaders} is covered without being listed here.
     */
    private static List<Path> shippedShaders() throws IOException, URISyntaxException {
        URL root = ShaderCompileTest.class.getResource("/shaders");
        if (root == null) {
            return List.of();
        }
        try (Stream<Path> tree = Files.walk(Path.of(root.toURI()))) {
            return new ArrayList<>(tree.filter(Files::isRegularFile).toList());
        }
    }
}
