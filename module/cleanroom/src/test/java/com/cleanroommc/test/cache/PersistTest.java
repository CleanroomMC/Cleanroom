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
import com.cleanroommc.cleanroom.cache.Persist;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

public class PersistTest {

    @TempDir Path dir;

    private String mods = "a";

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @BeforeEach
    void configs() throws IOException {
        Files.createDirectories(dir.resolve("config"));
        Files.writeString(dir.resolve("config/a.cfg"), "a=1");
    }

    @Test
    void aTypedWriteKeepsTheValueAtTheTimeOfTheCall() {
        open();
        Persist store = Persist.store("test/store", Instance.MODS);
        StringBuilder value = new StringBuilder("one");
        store.put("entry", "old", BytesWriter::text);
        store.put("entry", value, (out, text) -> out.text(text.toString()));
        value.append(" changed");
        store.flush();

        open();
        Persist reopened = Persist.store("test/store", Instance.MODS);
        assertThat(reopened.get("entry", BytesReader::text)).isEqualTo("one");
        assertThat(reopened.get("missing", BytesReader::text)).isNull();
    }

    @Test
    void writesStayInOrder() {
        open();
        Persist store = Persist.store("test/store", Instance.MODS);
        for (int i = 0; i < 20; i++) {
            store.put("entry", bytes("v" + i));
        }
        store.flush();

        assertThat(store.get("entry")).isEqualTo(bytes("v19"));
    }

    @Test
    void aWriteThatThrowsLeavesLaterWrites() {
        open();
        Persist store = Persist.store("test/store", Instance.MODS);
        store.put("broken", () -> {
            throw new NoClassDefFoundError("producer failed");
        });
        store.put("entry", bytes("one"));
        store.flush();

        assertThat(store.get("entry")).isEqualTo(bytes("one"));
    }

    @Test
    void aVersionBumpStartsEmpty() throws IOException {
        open();
        Persist store = Persist.store("test/store", Instance.MODS).version(1);
        store.put("entry", bytes("one"));
        store.flush();

        open();
        assertThat(Persist.store("test/store", Instance.MODS).version(2).get("entry")).isNull();
        assertThat(stores()).hasSize(2);
    }

    @Test
    void aChangedInputStartsEmpty() throws IOException {
        open();
        Persist store = Persist.store("test/store", Instance.MODS, Instance.CONFIGS);
        store.put("entry", bytes("one"));
        store.flush();
        Instance.current().loaded().join();

        Files.writeString(dir.resolve("config/a.cfg"), "a=2");
        open();
        assertThat(Persist.store("test/store", Instance.MODS, Instance.CONFIGS).get("entry")).isNull();

        mods = "b";
        open();
        assertThat(Persist.store("test/store", Instance.MODS, Instance.CONFIGS).get("entry")).isNull();
        assertThat(stores()).hasSize(3);
    }

    private Path[] stores() throws IOException {
        try (Stream<Path> children = Files.list(dir.resolve(".cleanroom/cache/bedrock/persist/test/store"))) {
            return children.toArray(Path[]::new);
        }
    }

    private void open() {
        String digest = mods;
        Map<String, Supplier<String>> computed = Map.of(Instance.MODS, () -> digest);
        Instance.open(dir, computed, Map.of());
    }

}
