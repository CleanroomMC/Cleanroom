/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.strata;

import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ScanReport;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Bedrock's side of Jar-in-Jar, against jars shaped as CleanroomGradle nests them.
 */
public class JarInJarTest {

    private static final String DEV_LIST = "cleanroom.bedrock.jij";

    @TempDir Path dir;

    /**
     * A version of {@code com.example:l}, holding a class named after the version.
     */
    private static byte[] library(String name, String version) throws IOException {
        return zip(Map.of("com/example/" + name + "/V" + version.replace(".", "") + ".class", new byte[0]));
    }

    private static byte[] sidecar(String coordinates, String range, String requiredBy) {
        return ("Manifest-Version: 1.0\nMaven-Artifact: " + coordinates + "\nVersion-Range: " + range
                + "\nRequired-By: " + requiredBy + "\n\n").getBytes(UTF_8);
    }

    /**
     * A jar nesting one library at CG's path, with its sidecar.
     */
    private static byte[] nesting(String name, String version, byte[] jar, String range, String requiredBy)
            throws IOException {
        String path = "META-INF/jij/com.example/" + name + "-" + version + ".jar";
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(path, jar);
        entries.put(path + ".meta", sidecar("com.example:" + name + ":" + version, range, requiredBy));
        return zip(entries);
    }

    @AfterEach
    void clearProperties() {
        System.clearProperty(DEV_LIST);
        System.setProperty("cleanroom.bedrock.cache", "false");
    }

    @Test
    void aParentLosingLaterGivesItsLibraryBackToTheVersionItOutbid() throws IOException {
        mod("a.jar", nesting("l", "1.0", library("l", "1.0"), "[1.0,)", "com.example:a"));
        mod("x.jar", nesting("b", "1.0", nesting("l", "2.0", library("l", "2.0"), "[1.0,)", "com.example:b"), "[1.0,)",
                        "com.example:x"));
        mod("y.jar", nesting("b", "1.1", nesting("l", "1.5", library("l", "1.5"), "[1.0,)", "com.example:b"), "[1.0,)",
                        "com.example:y"));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.source("com/example/l/V15")).isNotNull();
        assertThat(index.source("com/example/l/V20")).isNull();
        assertThat(index.source("com/example/l/V10")).isNull();
    }

    @Test
    void theNewestVersionEveryRangeAcceptsWins() throws IOException {
        mod("a.jar", nesting("l", "1.0", library("l", "1.0"), "[1.0,2.0)", "com.example:a"));
        mod("b.jar", nesting("l", "2.0", library("l", "2.0"), "[1.0,)", "com.example:b"));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.source("com/example/l/V10")).isNotNull();
        assertThat(index.source("com/example/l/V20")).isNull();
    }

    @Test
    void noFittingVersionFailsTheLaunchNamingTheRequesters() throws IOException {
        mod("a.jar", nesting("l", "1.0", library("l", "1.0"), "[1.0,1.1)", "com.example:a"));
        mod("b.jar", nesting("l", "2.0", library("l", "2.0"), "[2.0,)", "com.example:b"));

        assertThatThrownBy(() -> Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide))
                .isInstanceOf(ScanReport.class)
                .hasMessageContaining("No version of l fits")
                .hasMessageContaining("[1.0,1.1) required by a.jar")
                .hasMessageContaining("[2.0,) required by b.jar");
    }

    @Test
    void everyParentNestingTheSameJarKeepsItsRange() throws IOException {
        byte[] shared = library("l", "1.0");
        mod("a.jar", nesting("l", "1.0", shared, "[1.0,2.0)", "com.example:a"));
        mod("b.jar", nesting("l", "1.0", shared, "[1.0,1.5)", "com.example:b"));
        mod("c.jar", nesting("l", "1.8", library("l", "1.8"), "[1.0,)", "com.example:c"));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.source("com/example/l/V10")).isNotNull();
        assertThat(index.source("com/example/l/V18")).isNull();
        assertThat(index.mods().requesters("com.example:l")).containsExactlyInAnyOrder("a.jar", "b.jar", "c.jar");
    }

    @Test
    void aTopLevelCopyTakesTheNestedIdentity() throws IOException {
        byte[] old = library("l", "1.0");
        mod("a.jar", nesting("l", "1.0", old, "[1.0,)", "com.example:a"));
        Path copy = mod("l.jar", old);
        mod("b.jar", nesting("l", "2.0", library("l", "2.0"), "[1.0,)", "com.example:b"));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide);

        assertThat(index.source(copy)).isNull();
        assertThat(index.source("com/example/l/V20")).isNotNull();
        assertThat(index.source("com/example/l/V10")).isNull();
    }

    @Test
    void onlyLibrariesNestThroughJarInJar() throws IOException {
        mod("forge.jar", nesting("f", "1.0", zip(Map.of("mcmod.info", "[{\"modid\": \"f\"}]".getBytes(UTF_8))),
                        "[1.0,)", "com.example:forge"));
        mod("core.jar", nesting("c", "1.0", zip(Map.of("META-INF/MANIFEST.MF",
                                "Manifest-Version: 1.0\nFMLCorePlugin: com.example.Plugin\n\n".getBytes(UTF_8))),
                        "[1.0,)", "com.example:core"));
        mod("cleanroom.jar", nesting("m", "1.0", zip(Map.of("mod.json",
                                "{\"id\": \"nestedmod\", \"version\": \"1.0\"}".getBytes(UTF_8))),
                        "[1.0,)", "com.example:cleanroom"));
        mod("library.jar", nesting("k", "1.0", zip(Map.of("mod.json",
                                "{\"id\": \"nestedlib\", \"version\": \"1.0\", \"kind\": \"library\"}".getBytes(UTF_8))),
                        "[1.0,)", "com.example:library"));

        assertThatThrownBy(() -> Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide))
                .isInstanceOf(ScanReport.class)
                .hasMessageContaining("forge.jar nests f-1.0.jar, which is a Forge mod")
                .hasMessageContaining("core.jar nests c-1.0.jar, which is a coremod")
                .hasMessageContaining("cleanroom.jar nests m-1.0.jar, which is a mod")
                .hasMessageNotContaining("k-1.0.jar");
    }

    @Test
    void devListedJarsAreNestedSourcesOfTheirParent() throws IOException {
        Path classes = dir.resolve("build/classes/java/main");
        Files.createDirectories(classes.resolve("mod"));
        Files.write(classes.resolve("mod/Mod.class"), new byte[0]);
        Path dev = dir.resolve("libs/l-1.0.jar");
        Files.createDirectories(dev.getParent());
        Files.write(dev, library("l", "1.0"));
        Path list = dir.resolve("jij.mf");
        Files.writeString(list,
                "Manifest-Version: 1.0\n\nName: " + dev.toAbsolutePath() + "\nParent: " + classes.toAbsolutePath()
                        + "\nMaven-Artifact: com.example:l:1.0\nVersion-Range: [1.0,)\n"
                        + "Required-By: com.example:mymod\n\n");
        System.setProperty(DEV_LIST, list.toString());
        mod("b.jar", nesting("l", "2.0", library("l", "2.0"), "[1.0,)", "com.example:b"));

        SourceIndex index = Bedrock.scan(launch(dir), List.of(classes, dev), ScalaProvider::provide);

        assertThat(index.source(dev)).isNull();
        assertThat(index.source("com/example/l/V20")).isNotNull();

        System.clearProperty(DEV_LIST);
        Files.delete(dir.resolve("mods/b.jar"));
        System.setProperty(DEV_LIST, list.toString());
        Source source = Objects.requireNonNull(Bedrock.scan(launch(dir), List.of(classes, dev), ScalaProvider::provide)
                        .source("com/example/l/V10"))
                .source();
        assertThat(source.origin()).isEqualTo(Source.Origin.NESTED);
        assertThat(Objects.requireNonNull(source.parent()).path()).isEqualTo(classes.toAbsolutePath().normalize());
    }

    @Test
    void everyNestedJarIsALibraryModsCanRequire() throws IOException {
        mod("a.jar", nesting("l", "1.0", library("l", "1.0"), "[1.0,)", "com.example:a"));

        ModDescriptor library = Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide)
                .mods()
                .library("com.example:l");

        assertThat(library).isNotNull();
        assertThat(library.kind()).isEqualTo(ModDescriptor.Kind.LIBRARY);
        assertThat(library.version()).isEqualTo("1.0");
        assertThat(library.name()).isEqualTo("l");

        mod("needs.jar", zip(Map.of("mod.json",
                        "{\"id\": \"needs\", \"version\": \"1.0\", \"requires\": {\"com.example:l\": \"[2.0,)\"}}".getBytes(UTF_8))));
        assertThatThrownBy(() -> Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide))
                .isInstanceOf(ScanReport.class)
                .hasMessageContaining("needs com.example:l [2.0,), and 1.0 is installed");
    }

    private Path mod(String file, byte[] jar) throws IOException {
        Path path = dir.resolve("mods").resolve(file);
        Files.createDirectories(path.getParent());
        Files.write(path, jar);
        return path;
    }

}
