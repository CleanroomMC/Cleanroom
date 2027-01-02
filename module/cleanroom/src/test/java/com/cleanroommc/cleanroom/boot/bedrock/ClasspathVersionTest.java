/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ClasspathVersionTest {

    @ParameterizedTest
    @CsvSource({ "com.cleanroommc:vectra, 1.0.0", "com.google.guava:guava, 33.6.0-jre" })
    void mavenAndGradleLayoutsGiveTheVersion(String key, String version) {
        List<Path> classpath = List.of(Path.of("/game/libraries/com/cleanroommc/vectra-extra/2.0/vectra-extra-2.0.jar"),
                Path.of("/game/libraries/com/cleanroommc/vectra/1.0.0/vectra-1.0.0.jar"),
                Path.of("/home/.gradle/caches/modules-2/files-2.1/com.google.guava/guava/33.6.0-jre/abc123/guava-33.6.0-jre.jar"));

        assertThat(DeclaredMods.classpathVersion(key, classpath)).isEqualTo(version);
    }

}
