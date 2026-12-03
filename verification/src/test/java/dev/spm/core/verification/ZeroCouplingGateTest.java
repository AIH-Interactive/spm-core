package dev.spm.core.verification;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * M0 static gate: the host-neutral core modules ({@code api}, {@code scene}, {@code runtime}) must not
 * reference the Minecraft, JOML or legacy micaftic namespaces — neither in source nor in compiled
 * products. The point of the adaptive-engine migration is that these three modules stay loadable
 * without a game runtime, so one leaked {@code net.minecraft} type would silently re-couple the core
 * to a host.
 *
 * <p>The gate fails closed, listing at most {@value #MAX_VIOLATIONS} entries as
 * {@code prefix -> file:line}. When pre-existing violations must not block parallel work, pass
 * {@code -Dspm.zeroCoupling.recordOnly=true} to print the same list and let the test pass.
 * {@code gateDetectsSyntheticViolations} keeps the scanner itself honest.
 */
class ZeroCouplingGateTest {
    private static final List<String> MODULES = List.of("api", "scene", "runtime");
    private static final List<String> FORBIDDEN_SOURCE = List.of("net.minecraft.", "org.joml.", "com.micaftic.");
    private static final List<String> FORBIDDEN_BYTECODE = List.of("net/minecraft/", "org/joml/", "com/micaftic/",
            "net.minecraft.", "org.joml.", "com.micaftic.");
    /**
     * Import surface of the host-neutral modules: own namespace, JDK, and third-party pure-Java
     * libraries only. {@code org.joml} is deliberately absent — vector math belongs to the host.
     */
    private static final Set<String> REGISTERED_IMPORT_ROOTS = Set.of("dev.spm.core.", "java.", "javax.",
            "io.airlift.", "com.google.gson.");

    private static final int MAX_VIOLATIONS = 50;
    private static final String RECORD_ONLY_PROPERTY = "spm.zeroCoupling.recordOnly";

    @Test
    void sourcesHaveNoHostRuntimeCoupling() throws IOException {
        List<String> violations = new ArrayList<>();
        int scanned = scanSources(moduleSourceRoots(), violations);
        assertTrue(scanned > 0, "no Java sources found under the api/scene/runtime source roots of " + repoRoot());
        System.out.println("[zero-coupling] sources: scanned " + scanned + ", violations " + violations.size());
        enforce("source coupling", violations);
    }

    @Test
    void compiledProductsHaveNoHostRuntimeCoupling() throws IOException {
        List<String> violations = new ArrayList<>();
        int scanned = 0;
        for (String module : MODULES) {
            scanned += scanClasses(repoRoot().resolve(module).resolve("build/classes/java/main"), violations);
            Path libs = repoRoot().resolve(module).resolve("build/libs");
            if (!Files.isDirectory(libs)) {
                continue;
            }
            try (Stream<Path> jars = Files.list(libs)) {
                for (Path jar : jars.filter(ZeroCouplingGateTest::isProductJar).sorted().toList()) {
                    scanned += scanJar(jar, violations);
                }
            }
        }
        assertTrue(scanned > 0, "no compiled " + MODULES + " products under " + repoRoot()
                + "; run :api:jar :scene:jar :runtime:jar first");
        System.out.println("[zero-coupling] bytecode: scanned " + scanned + ", violations " + violations.size());
        enforce("bytecode coupling", violations);
    }

    @Test
    void importsStayInsideTheRegisteredWhitelist() throws IOException {
        List<String> violations = new ArrayList<>();
        int scanned = scanImports(moduleSourceRoots(), violations);
        System.out.println("[zero-coupling] imports: scanned " + scanned + ", unregistered " + violations.size());
        enforce("unregistered import", violations);
    }

    /**
     * Negative control: a synthetic leak in every scanned dimension must be reported in the documented
     * shape, and a clean source must stay silent. Without this the gate could pass by scanning nothing.
     */
    @Test
    void gateDetectsSyntheticViolations(@TempDir Path temp) throws IOException {
        Path root = temp.resolve("api/src/main/java");
        Files.createDirectories(root);
        Path leak = root.resolve("Leak.java");
        Files.writeString(leak, "import org.joml.Matrix4f;\nclass Leak { net.minecraft.client.Minecraft value; }\n",
                StandardCharsets.UTF_8);
        Files.writeString(root.resolve("Clean.java"), "import java.util.List;\nclass Clean { List<String> names; }\n",
                StandardCharsets.UTF_8);

        String where = display(leak);
        List<String> coupling = new ArrayList<>();
        assertEquals(2, scanSources(List.of(root), coupling), "both synthetic sources must be scanned");
        assertTrue(coupling.contains("org.joml. -> " + where + ":1"), coupling.toString());
        assertTrue(coupling.contains("net.minecraft. -> " + where + ":2"), coupling.toString());
        assertEquals(2, coupling.size(), "the clean source must not be reported: " + coupling);

        List<String> imports = new ArrayList<>();
        assertEquals(2, scanImports(List.of(root), imports));
        assertEquals(List.of("org.joml.Matrix4f -> " + where + ":1"), imports);

        List<String> bytecode = new ArrayList<>();
        inspect("net/minecraft/client/Minecraft".getBytes(StandardCharsets.ISO_8859_1), "Leak.class", bytecode);
        assertEquals(List.of("net/minecraft/ -> Leak.class"), bytecode);
        List<String> cleanBytecode = new ArrayList<>();
        inspect("dev/spm/core/api/ModelDocument".getBytes(StandardCharsets.ISO_8859_1), "ModelDocument.class",
                cleanBytecode);
        assertEquals(List.of(), cleanBytecode);
    }

    private static int scanSources(List<Path> roots, List<String> violations) throws IOException {
        int scanned = 0;
        for (Path root : roots) {
            for (Path file : javaFiles(root)) {
                scanned++;
                String where = display(file);
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int index = 0; index < lines.size(); index++) {
                    String line = lines.get(index).trim();
                    if (line.isEmpty() || line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) {
                        continue;
                    }
                    for (String prefix : FORBIDDEN_SOURCE) {
                        if (line.contains(prefix)) {
                            violations.add(prefix + " -> " + where + ":" + (index + 1));
                        }
                    }
                }
            }
        }
        return scanned;
    }

    private static int scanImports(List<Path> roots, List<String> violations) throws IOException {
        int scanned = 0;
        for (Path root : roots) {
            for (Path file : javaFiles(root)) {
                String where = display(file);
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int index = 0; index < lines.size(); index++) {
                    String line = lines.get(index).trim();
                    if (!line.startsWith("import ")) {
                        continue;
                    }
                    scanned++;
                    String target = line.substring("import ".length()).replace("static ", "").replace(";", "").trim();
                    if (target.isEmpty() || REGISTERED_IMPORT_ROOTS.stream().anyMatch(target::startsWith)) {
                        continue;
                    }
                    violations.add(target + " -> " + where + ":" + (index + 1));
                }
            }
        }
        return scanned;
    }

    private static int scanClasses(Path classes, List<String> violations) throws IOException {
        if (!Files.isDirectory(classes)) {
            return 0;
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(classes)) {
            files = walk.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".class"))
                    .sorted().toList();
        }
        for (Path file : files) {
            inspect(Files.readAllBytes(file), display(file), violations);
        }
        return files.size();
    }

    private static int scanJar(Path jar, List<String> violations) throws IOException {
        int count = 0;
        try (JarFile file = new JarFile(jar.toFile())) {
            var entries = file.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                try (var input = file.getInputStream(entry)) {
                    inspect(input.readAllBytes(), display(jar) + "!" + entry.getName(), violations);
                }
                count++;
            }
        }
        return count;
    }

    private static void inspect(byte[] bytes, String where, List<String> violations) {
        String pool = new String(bytes, StandardCharsets.ISO_8859_1);
        for (String token : FORBIDDEN_BYTECODE) {
            if (pool.contains(token)) {
                violations.add(token + " -> " + where);
            }
        }
    }

    private static boolean isProductJar(Path path) {
        String name = path.getFileName().toString();
        return name.endsWith(".jar") && !name.endsWith("-sources.jar") && !name.endsWith("-javadoc.jar");
    }

    /**
     * Fails with the de-duplicated violation list, or prints it and passes when the caller opted into
     * record mode. The escape hatch is explicit so the default build stays strict.
     */
    private static void enforce(String label, List<String> violations) {
        if (violations.isEmpty()) {
            return;
        }
        List<String> ordered = List.copyOf(new LinkedHashSet<>(violations));
        int shown = Math.min(MAX_VIOLATIONS, ordered.size());
        String message = label + ": " + ordered.size() + " violation(s) in " + MODULES + ", showing " + shown
                + System.lineSeparator() + String.join(System.lineSeparator(), ordered.subList(0, shown));
        if (Boolean.getBoolean(RECORD_ONLY_PROPERTY)) {
            System.out.println("[zero-coupling][RECORD-ONLY] " + message);
            return;
        }
        fail(message);
    }

    private static List<Path> moduleSourceRoots() {
        List<Path> roots = new ArrayList<>();
        for (String module : MODULES) {
            Path root = repoRoot().resolve(module).resolve("src/main/java");
            if (Files.isDirectory(root)) {
                roots.add(root);
            }
        }
        assertEquals(MODULES.size(), roots.size(),
                "missing src/main/java for a host-neutral module under " + repoRoot() + ": " + roots);
        return roots;
    }

    private static List<Path> javaFiles(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted().toList();
        }
    }

    /** Repository-relative display path, or absolute when the file lives outside the repository. */
    private static String display(Path path) {
        Path absolute = path.toAbsolutePath().normalize();
        Path root = repoRoot();
        String shown = absolute.startsWith(root) ? root.relativize(absolute).toString() : absolute.toString();
        return shown.replace('\\', '/');
    }

    private static Path repoRoot() {
        Path start = Path.of("").toAbsolutePath();
        for (Path candidate = start; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("settings.gradle"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("cannot locate the spm-core repository root (settings.gradle) from " + start);
    }
}
