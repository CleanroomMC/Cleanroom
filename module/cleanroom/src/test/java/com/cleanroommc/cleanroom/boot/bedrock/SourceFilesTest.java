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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SourceFilesTest {

    @TempDir Path dir;

    @Test
    void aLocationKeepsLettersOutsideAscii() throws Exception {
        Path folder = Files.createDirectory(dir.resolve("m\u00f6ds #1!"));
        assertThat(SourceFiles.location(folder).getPath()).contains("m\u00f6ds");
        assertThat(new File(SourceFiles.location(folder).toURI())).isEqualTo(folder.toFile());
        assertThat(new File(SourceFiles.file(SourceFiles.location(folder)))).isEqualTo(folder.toFile());
    }

}
