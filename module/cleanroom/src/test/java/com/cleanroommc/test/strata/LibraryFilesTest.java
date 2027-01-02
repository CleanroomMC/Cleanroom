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
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredMods;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Libraries declared by files under {@link ModDescriptor#LIBRARY_DIRECTORY}.
 */
public class LibraryFilesTest {

    private static final String MOD = "{\"id\": \"shader\", \"version\": \"1.0\"}";

    @TempDir Path dir;

    private static byte[] bytes(String text) {
        return text.getBytes(UTF_8);
    }

    @AfterEach
    void reset() {
        System.setProperty("cleanroom.bedrock.cache", "false");
    }

    @Test
    void aShadedLibraryIsListedUnderTheModShadingIt() throws IOException {
        mod("shader.jar", Map.of("mod.json", bytes(MOD), "META-INF/cleanroom/libraries/l.json",
                        bytes("{\"maven\": \"com.example:l\", \"version\": \"1.2\", \"name\": \"L\", "
                                        + "\"description\": \"Does things\"}")));

        DeclaredMods mods = mods();
        ModDescriptor library = mods.library("com.example:l");

        assertThat(library).isNotNull();
        assertThat(library.kind()).isEqualTo(ModDescriptor.Kind.LIBRARY);
        assertThat(library.version()).isEqualTo("1.2");
        assertThat(library.name()).isEqualTo("L");
        assertThat(library.about().description()).isEqualTo("Does things");
        assertThat(mods.libraries().containsKey("com.example:l")).isTrue();
        assertThat(mods.requesters("com.example:l")).containsExactly("shader");
        assertThat(mods.all()).extracting(ModDescriptor::id).doesNotContain("com.example:l");
    }

    @Test
    void aModProvidingAKeyIsTheLibraryAndKeepsItsId() throws IOException {
        mod("shader.jar", Map.of("mod.json", bytes(MOD), "META-INF/cleanroom/libraries/l.json",
                        bytes("{\"maven\": \"com.example:l\", \"version\": \"1.0\"}")));
        mod("l.jar", Map.of("mod.json",
                        bytes("{\"id\": \"lmod\", \"version\": \"2.0\", \"provides\": [\"com.example:l\"]}")));
        mod("needs.jar", Map.of("mod.json",
                        bytes("{\"id\": \"needs\", \"version\": \"1.0\", \"requires\": {\"com.example:l\": "
                                        + "\"[2.0,)\"}}")));

        DeclaredMods mods = mods();

        assertThat(Objects.requireNonNull(mods.library("com.example:l")).id()).isEqualTo("lmod");
        assertThat(mods.get("com.example:l")).isNull();
        assertThat(mods.isLoaded("com.example:l")).isFalse();
        assertThat(mods.isLoaded("lmod")).isTrue();
        assertThat(mods.requesters("com.example:l")).contains("shader", "needs");
    }

    @Test
    void cleanroomsOwnFilesParse() throws IOException, URISyntaxException {
        Path directory = Path.of(Objects.requireNonNull(LibraryFilesTest.class.getResource("/"
                                + ModDescriptor.LIBRARY_DIRECTORY))
                        .toURI());
        List<String> problems = new ArrayList<>();
        List<ModDescriptor> libraries = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".json")).toList()) {
                Facets.LibraryFile parsed = ModDescriptors.parseLibrary(Files.readAllBytes(file),
                        file.getFileName().toString(), "Cleanroom", problems);
                ModDescriptor library = parsed == null ? null : parsed.library();
                if (library != null) {
                    libraries.add(library);
                }
                String icon = library == null ? null : library.about().art().icon();
                if (icon != null) {
                    assertThat(LibraryFilesTest.class.getResource("/" + icon)).as(icon).isNotNull();
                }
            }
        }

        assertThat(problems).isEmpty();
        assertThat(libraries)
                .extracting(ModDescriptor::id)
                .contains("com.cleanroommc:vectra", "zone.rong:imaginebreaker", "lzma:lzma", "java3d:vecmath");
    }

    private DeclaredMods mods() {
        return Bedrock.scan(launch(dir), List.of(), ScalaProvider::provide).mods();
    }

    private void mod(String jar, Map<String, byte[]> entries) throws IOException {
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/" + jar), zip(entries));
    }

}
