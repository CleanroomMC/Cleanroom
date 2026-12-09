/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class LwjglyCacheTest {

    private static final byte[] GL11 = { 1, 2, 3 };
    private static final byte[] MERGED = { 1, 2, 3, 4 };
    private static final byte[] SYS = { 5, 6 };

    @Test
    void aLaterLaunchGetsTheMergeForTheSameInput(@TempDir Path directory) throws Exception {
        LwjglyCache first = LwjglyCache.open(directory, "a");
        assertThat(first.get("org/lwjgl/opengl/GL11", GL11)).isNull();
        first.put("org/lwjgl/opengl/GL11", GL11, MERGED);
        first.put("org/lwjgl/Sys", SYS, SYS.clone());
        first.save();

        LwjglyCache second = LwjglyCache.open(directory, "a");
        assertThat(second.get("org/lwjgl/opengl/GL11", GL11.clone())).containsExactly(MERGED);
        assertThat(second.get("org/lwjgl/Sys", SYS)).isSameAs(SYS);
        assertThat(second.get("org/lwjgl/opengl/GL11", new byte[] { 1, 2, 9 })).isNull();
    }

    @Test
    void aTruncatedOrExtendedFileReadsEmpty(@TempDir Path directory) throws Exception {
        LwjglyCache cache = LwjglyCache.open(directory, "a");
        cache.put("org/lwjgl/opengl/GL11", GL11, MERGED);
        cache.save();
        Path file = directory.resolve("a-1.bin");
        byte[] saved = Files.readAllBytes(file);

        Files.write(file, Arrays.copyOf(saved, saved.length - 1));
        assertThat(LwjglyCache.open(directory, "a").get("org/lwjgl/opengl/GL11", GL11)).isNull();

        Files.write(file, Arrays.copyOf(saved, saved.length + 1));
        assertThat(LwjglyCache.open(directory, "a").get("org/lwjgl/opengl/GL11", GL11)).isNull();
    }

}
