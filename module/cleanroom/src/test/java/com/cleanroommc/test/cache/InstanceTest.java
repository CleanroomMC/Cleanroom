/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.cache;

import com.cleanroommc.cleanroom.cache.Instance;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class InstanceTest {

    @TempDir Path dir;

    @BeforeEach
    void configs() throws IOException {
        Files.createDirectories(dir.resolve("config/sub"));
        Files.writeString(dir.resolve("config/a.cfg"), "a=1");
        Files.writeString(dir.resolve("config/sub/b.cfg"), "b=1");
    }

    @ParameterizedTest
    @CsvSource({ "sub/b.cfg, b=22", "c.cfg, ''" })
    void changedAndNewFilesInvalidateTheDigest(String path, String content) throws IOException {
        Instance first = open();
        String digest = first.digest(Instance.CONFIGS);
        first.loaded().join();

        Files.writeString(dir.resolve("config").resolve(path), content);

        Instance second = open();
        assertThat(second.digest(Instance.CONFIGS)).isNotEqualTo(digest);
        assertThat(second.hashed()).isEqualTo(1);
    }

    @Test
    void writesWhileLoadingKeepTheDigest() throws IOException {
        Instance first = open();
        String digest = first.digest(Instance.CONFIGS);
        Files.writeString(dir.resolve("config/a.cfg"), "a=1\n# rewritten by its mod");
        first.loaded().join();

        Instance second = open();

        assertThat(second.digest(Instance.CONFIGS)).isEqualTo(digest);
        assertThat(second.hashed()).isZero();
    }

    @Test
    void writesAfterLoadingChangeTheDigest() throws IOException {
        Instance first = open();
        String digest = first.digest(Instance.CONFIGS);
        first.loaded().join();
        Files.writeString(dir.resolve("config/a.cfg"), "a=2 set in game");
        first.exited();

        assertThat(open().digest(Instance.CONFIGS)).isNotEqualTo(digest);
    }

    private Instance open() {
        return open(Map.of());
    }

    private Instance open(Map<String, List<String>> declarations) {
        return Instance.open(dir, Map.of(Instance.CLEANROOM, () -> "build"), declarations);
    }

}
