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

import com.cleanroommc.cleanroom.cache.Cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.zip.CRC32;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;

class ContentsTest {

    private static final byte[] ORIGINAL = "original".getBytes(UTF_8);

    @TempDir Path dir;

    private static long crc(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    @Test
    void sameSizeEditIsStoredAgain() throws IOException {
        Cache cache = Cache.instance(dir).namespace("nested");
        Path stored = store(cache, "key");

        Files.writeString(stored, "tampered");

        assertThat(cache.stored("key", "nested.jar", ORIGINAL.length, crc(ORIGINAL))).isNull();
        assertThat(store(cache, "key")).hasBinaryContent(ORIGINAL);
    }

    @Test
    void contentThatMissesItsCrcIsRefused() {
        Cache cache = Cache.instance(dir).namespace("nested");

        assertThatIOException().isThrownBy(() -> cache.store("key", "nested.jar", ORIGINAL.length, 0,
                () -> new ByteArrayInputStream(ORIGINAL)));
        assertThat(cache.root().resolve("key")).doesNotExist();
    }

    @Test
    void entriesNoLaunchTouchedAreEvicted() throws IOException {
        Cache cache = Cache.instance(dir);
        Cache nested = cache.namespace("nested");
        Path old = store(nested, "old");
        Path fresh = store(nested, "fresh");
        Path entry = cache.namespace("files").fromString("hello").put("deep/old.txt");
        Path kept = cache.namespace("files").fromString("hello").put("deep/fresh.txt");
        FileTime past = FileTime.from(Instant.now().minus(Duration.ofDays(30)));
        Files.setLastModifiedTime(old.getParent(), past);
        Files.setLastModifiedTime(cache.root().resolve("files/deep/old.txt.versions"), past);

        cache.evict(Duration.ofDays(14));

        assertThat(old.getParent()).doesNotExist();
        assertThat(fresh).exists();
        assertThat(entry).doesNotExist();
        assertThat(cache.root().resolve("files/deep/old.txt.meta")).doesNotExist();
        assertThat(cache.root().resolve("files/deep/old.txt.lock")).exists();
        assertThat(kept).exists();
        assertThat(cache.namespace("files").existing("deep/old.txt")).isNull();
        assertThat(cache.namespace("files").existing("deep/fresh.txt")).isEqualTo(kept);
    }

    private Path store(Cache cache, String key) throws IOException {
        return cache.store(key, "nested.jar", ORIGINAL.length, crc(ORIGINAL), () -> new ByteArrayInputStream(ORIGINAL));
    }

}
