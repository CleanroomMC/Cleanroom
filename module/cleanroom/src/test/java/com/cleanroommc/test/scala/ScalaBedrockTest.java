/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.scala;

import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.cache.Cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.Certificate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.jar.JarFile;

import static com.cleanroommc.test.TestZips.sign;
import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static com.cleanroommc.test.strata.BedrockTest.scan;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Bedrock's Scala step on jars that need no runtime download: the scan's Scala facets, a shim jar rewritten and read in
 * place of its original, jars nested in it, a warm launch from the pack and the original's certificates.
 */
public class ScalaBedrockTest {

    private static final String CACHE = "cleanroom.bedrock.cache";
    private static final String OFFLINE = "cleanroom.cache.offline";
    private static final String SCALA = "cleanroom.scala";
    private static final String GLOBAL = "cleanroom.cache.root.global";

    private final String global = System.getProperty(GLOBAL);

    @TempDir Path dir;

    /**
     * Puts a runtime the test classpath holds where {@link ScalaProvider} would download it, under the same name.
     */
    private static Path seed(String heldClass) throws Exception {
        Path jar = held(heldClass);
        return Cache.global().namespace("scala").fromFile(jar).get(jar.getFileName().toString());
    }

    private static Path held(String heldClass) throws Exception {
        URL resource = Objects.requireNonNull(ScalaBedrockTest.class.getClassLoader().getResource(heldClass));
        return Path.of(((JarURLConnection) resource.openConnection()).getJarFileURL().toURI());
    }

    /**
     * A class with one field of {@code type}, which is all the scanner needs to see a reference.
     */
    private static byte[] referencing(String name, String type) {
        return ClassFile.of()
                .build(ClassDesc.ofInternalName(name), builder -> builder.withVersion(ClassFile.JAVA_8_VERSION, 0)
                                .withField("field", ClassDesc.ofDescriptor("L" + type + ";"), ClassFile.ACC_PUBLIC));
    }

    private static byte[] scalaSigned(String name) {
        return ClassFile.of()
                .build(ClassDesc.ofInternalName(name), builder -> builder.withVersion(ClassFile.JAVA_8_VERSION, 0)
                                .with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(
                                        ClassDesc.ofInternalName("scala/reflect/ScalaSignature")))));
    }

    private static SourceScan holding(SourceIndex index, String entry) {
        return index.sources().stream().filter(scan -> scan.has(entry)).findFirst().orElseThrow();
    }

    @AfterEach
    void clearCache() {
        System.setProperty(CACHE, "false");
        System.clearProperty(OFFLINE);
        System.clearProperty(SCALA);
        System.setProperty(GLOBAL, global);
    }

    @Test
    void scalaIsListedOnlyForModsThatNeedItOrWhenForced() throws IOException {
        List<Path> game = game();
        shimMod();
        assertThat(Bedrock.scan(launch(dir), game, ScalaProvider::provide).mods().isLoaded("scala")).isFalse();

        System.setProperty(SCALA, "true");
        assertThat(Bedrock.scan(launch(dir), game, ScalaProvider::provide).mods().isLoaded("scala")).isTrue();
        System.setProperty(SCALA, "false");

        String optional = "{\"id\": \"example\", \"version\": \"1.0\", \"optional\": {\"scalar\": \"*\"}}";
        write("mods/example.jar", Map.of("mod.json", optional.getBytes(StandardCharsets.UTF_8)));
        assertThat(Bedrock.scan(launch(dir), game, ScalaProvider::provide).mods().isLoaded("scala")).isFalse();

        String required = "{\"id\": \"example\", \"version\": \"1.0\", \"requires\": {\"scalar\": \"*\"}}";
        write("mods/example.jar", Map.of("mod.json", required.getBytes(StandardCharsets.UTF_8)));
        assertThat(Bedrock.scan(launch(dir), game, ScalaProvider::provide).mods().isLoaded("scala")).isTrue();
        Files.delete(dir.resolve("mods/example.jar"));

        write("mods/modern.jar", Map.of("com/example/Modern.tasty", new byte[0]));
        write("mods/runtime.jar", Map.of("scala/Predef.class", new byte[0]));
        assertThat(Bedrock.scan(launch(dir), game, ScalaProvider::provide).mods().isLoaded("scala")).isTrue();
    }

    @Test
    void aRuntimePutByHandIsTaken() throws Exception {
        Path cache = coldCache();
        legacyAndConfig();
        assertThat(missing().problems()).hasSize(2);

        Path scala211 = Files.copy(held("scala211/DeprecatedPredef.class"), cache.resolve("scala211-1.0.0.jar"));
        assertThat(missing().problems()).singleElement().asString().startsWith("config-1.2.1.jar is missing");
        Path config = Files.copy(held("com/typesafe/config/Config.class"), cache.resolve("config-1.2.1.jar"));
        assertThat(holding(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide),
                "scala211/Predef.class")).isNotNull();

        Files.delete(scala211);
        Files.delete(config);
        assertThat(holding(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide),
                "com/typesafe/config/Config.class")).isNotNull();
    }

    @Test
    void aWrongRuntimePutByHandIsNamed() throws IOException {
        Path cache = coldCache();
        legacyAndConfig();
        Path wrong = Files.writeString(Files.createDirectories(cache).resolve("scala211-1.0.0.jar"), "half a jar");

        assertThat(missing().problems())
                .filteredOn(problem -> problem.startsWith(wrong + " can't be used"))
                .singleElement()
                .asString()
                .contains("Expected SHA-256 99e99f89", "/scala211-1.0.0.jar")
                .doesNotContain("connection");
        assertThat(wrong).hasContent("half a jar");
    }

    @Test
    void facetsAndAShimJarReadInPlaceOfItsOriginal() throws IOException {
        Path shim = shimMod();
        write("mods/linked.jar", Map.of("com/example/Linked.class", referencing("com/example/Linked", "scala/Option")));
        write("mods/modern.jar", Map.of("com/example/Modern.class", referencing("com/example/Modern",
                                "scala/collection/IterableOnce")));
        write("mods/config.jar", Map.of("com/example/Configured.class", referencing("com/example/Configured",
                                "com/typesafe/config/Config")));
        // Bundled Scala and Config keep Scala 3 and Config from being fetched
        write("mods/runtimes.jar", Map.of("scala/Predef.class", new byte[0], "com/typesafe/config/Config.class",
                        new byte[0]));
        // A classpath jar can't be swapped, so Scala 2.11 isn't fetched for it either
        Path legacy = write("legacy.jar", Map.of("com/example/Legacy.class", scalaSigned("com/example/Legacy")));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(legacy), ScalaProvider::provide);

        assertThat(scan(index, "legacy.jar").facet(Facets.SCALA_LEGACY)).isTrue();
        assertThat(scan(index, "linked.jar").facet(Facets.SCALA_LINKED)).isTrue();
        assertThat(scan(index, "modern.jar").facet(Facets.SCALA_MODERN)).isTrue();
        assertThat(scan(index, "config.jar").facet(Facets.SCALA_CONFIG)).isTrue();
        assertThat(scan(index, "linked.jar").facet(Facets.SCALA_SHIM)).isNull();

        // The rewritten jar is what Bedrock read, and its classes no longer use Scala
        SourceScan rewritten = scan(index, "shim.jar");
        assertThat(rewritten.facet(Facets.SCALA_SHIM)).isNull();
        Path path = rewritten.source().path();
        assertThat(path)
                .isNotEqualTo(shim)
                .startsWith(Path.of(System.getProperty("cleanroom.cache.root.global")).toAbsolutePath().normalize());
        assertThat(rewritten.source().origin()).isEqualTo(Source.Origin.MOD);
        try (JarFile jar = new JarFile(path.toFile())) {
            byte[] shimClass = jar.getInputStream(jar.getEntry("com/example/Shim.class")).readAllBytes();
            assertThat(ClassFile.of()
                            .parse(shimClass)
                            .fields()
                            .getFirst()
                            .fieldType()
                            .stringValue()).isEqualTo("Ljava/lang/Object;");
        }
        assertThat(index.sources()).noneMatch(scan -> scan.source().path().equals(shim));
        assertThat(scan(index, "linked.jar").source().path()).isEqualTo(dir.resolve("mods/linked.jar"));

        // Jars nested in the original load with the rewritten jar
        Source inner = holding(index, "com/inner/Inner.class").source();
        assertThat(inner.origin()).isEqualTo(Source.Origin.NESTED);
        assertThat(Objects.requireNonNull(inner.parent()).path()).isEqualTo(path);
    }

    @Test
    void runtimesJoinAsGameSourcesAndScala211JarsAreRewritten() throws Exception {
        Path scala211 = seed("scala211/DeprecatedPredef.class");
        Path config = seed("com/typesafe/config/Config.class");
        System.setProperty(OFFLINE, "true");
        Path legacy = write("mods/legacy.jar", Map.of("com/example/Legacy.class", scalaSigned("com/example/Legacy")));
        write("mods/config.jar", Map.of("com/example/Configured.class", referencing("com/example/Configured",
                                "com/typesafe/config/Config")));

        SourceIndex index = Bedrock.scan(launch(dir), game(), ScalaProvider::provide);

        assertThat(index.mods().get("scalar")).isNotNull().extracting(ModDescriptor::id).isEqualTo("scala");
        assertThat(scan(index, "scala211-1.0.0.jar").source()).isEqualTo(new Source(scala211, Source.Origin.GAME));
        assertThat(scan(index, "config-1.2.1.jar").source()).isEqualTo(new Source(config, Source.Origin.GAME));
        assertThat(holding(index, "scala211/DeprecatedPredef.class").source().path()).isEqualTo(scala211);
        assertThat(scan(index, "legacy.jar").source().path()).isNotEqualTo(legacy);
    }

    @Test
    void aRewrittenClassKeepsTheOriginalsCertificates() throws Exception {
        Path shim = shimMod();
        sign(shim);
        Certificate[] signed;
        try (JarFile jar = new JarFile(shim.toFile(), true)) {
            var entry = jar.getJarEntry("com/example/Shim.class");
            jar.getInputStream(entry).readAllBytes();
            signed = entry.getCertificates();
        }
        assertThat(signed).isNotEmpty();

        Path rewritten = scan(Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide), "shim.jar").source().path();

        try (JarFile jar = new JarFile(rewritten.toFile())) {
            assertThat(jar.stream()).noneMatch(entry -> entry.getName().endsWith(".SF"));
        }
        try (URLClassLoader loader = new URLClassLoader(new URL[] { rewritten.toUri().toURL() },
                ClassLoader.getPlatformClassLoader())) {
            Class<?> clazz = loader.loadClass("com.example.Shim");
            assertThat(clazz.getProtectionDomain().getCodeSource().getCertificates()).isNull();
            assertThat(ScalaProvider.certificates(clazz, rewritten.toFile())).containsExactly(signed);
        }
    }

    /**
     * An empty global cache and no network.
     *
     * @return where the runtimes go
     */
    private Path coldCache() {
        System.setProperty(OFFLINE, "true");
        System.setProperty(GLOBAL, dir.resolve("cold").toString());
        return dir.resolve("cold/scala");
    }

    private List<Path> game() throws IOException {
        return List.of(write("game.jar", Map.of("META-INF/cleanroom/builtin-mods.json",
                        "[{ \"id\": \"scala\", \"version\": \"3.10.0\" }]".getBytes(StandardCharsets.UTF_8))));
    }

    private void legacyAndConfig() throws IOException {
        write("mods/legacy.jar", Map.of("com/example/Legacy.class", scalaSigned("com/example/Legacy")));
        write("mods/config.jar", Map.of("com/example/Configured.class", referencing("com/example/Configured",
                                "com/typesafe/config/Config")));
    }

    private ScalaProvider.MissingRuntimes missing() {
        return catchThrowableOfType(ScalaProvider.MissingRuntimes.class, () -> Bedrock.scan(launch(dir), List.of(),
                        ScalaProvider::provide));
    }

    private Path write(String name, Map<String, byte[]> entries) throws IOException {
        Path path = dir.resolve(name);
        Files.createDirectories(path.getParent());
        Files.write(path, zip(entries));
        return path;
    }

    private Path shimMod() throws IOException {
        return write("mods/shim.jar", Map.of("META-INF/MANIFEST.MF",
                        "Manifest-Version: 1.0\nContainedDeps: inner.jar\n\n".getBytes(StandardCharsets.UTF_8),
                        "com/example/Shim.class", referencing("com/example/Shim",
                                "scala/reflect/internal/Trees$Modifiers"),
                        "inner.jar", zip(Map.of("com/inner/Inner.class", referencing("com/inner/Inner",
                                        "java/lang/Object")))));
    }

}
