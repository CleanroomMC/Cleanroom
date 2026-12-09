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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class ZipIndexTest {

    @TempDir Path dir;

    private static byte[] content(Random random, int i) {
        // Half compressible text, half noise that deflate leaves near its size
        byte[] bytes = new byte[random.nextInt(4096)];
        if (i % 2 == 0) {
            byte[] text = ("{\"parent\":\"block/cube_all\",\"n\":" + i + "}").getBytes(UTF_8);
            for (int at = 0; at < bytes.length; at++) {
                bytes[at] = text[at % text.length];
            }
        } else {
            random.nextBytes(bytes);
        }
        return bytes;
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes, boolean stored) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        if (stored) {
            CRC32 crc = new CRC32();
            crc.update(bytes);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(bytes.length);
            entry.setCrc(crc.getValue());
        }
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    @Test
    void closingWhileReadingOnlyFailsReadsThatStartAfter() throws Exception {
        Path jar = dir.resolve("mod.jar");
        Random random = new Random(2);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i < 200; i++) {
                put(zip, "e" + i, content(random, i), false);
            }
        }
        for (int round = 0; round < 20; round++) {
            ZipIndex index = ZipIndex.open(jar);
            assertThat(index).isNotNull();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            List<Thread> threads = IntStream.range(0, 4).mapToObj(t -> Thread.ofPlatform().start(() -> {
                try {
                    for (int i = 0;; i = (i + 1) % 200) {
                        assertThat(index.read("e" + i)).isNotNull();
                    }
                } catch (IllegalStateException e) {
                    if (!e.getMessage().endsWith(" is closed")) {
                        failure.set(e);
                    }
                } catch (Throwable e) {
                    failure.set(e);
                }
            })).toList();
            Thread.sleep(5);
            index.close();
            for (Thread thread : threads) {
                thread.join();
            }
            assertThat(failure.get()).isNull();
        }
    }

    @Test
    void readsWhatZipFileReads() throws IOException {
        Path jar = dir.resolve("mod.jar");
        Random random = new Random(1);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            for (int i = 0; i < 2_000; i++) {
                String name = "assets/mod/" + (i % 3 == 0 ? "模型/" : "models/") + "thing_" + i + ".json";
                put(zip, name, content(random, i), i % 5 == 0);
            }
            zip.putNextEntry(new ZipEntry("assets/mod/models/"));
            zip.closeEntry();
        }
        try (ZipIndex index = ZipIndex.open(jar); ZipFile zip = new ZipFile(jar.toFile())) {
            assertThat(index).isNotNull();
            assertThat(index.signed()).isFalse();
            for (ZipEntry entry : Collections.list(zip.entries())) {
                assertThat(index.has(entry.getName())).as(entry.getName()).isTrue();
                String[] parts = entry.getName().split("/", 3);
                if (parts.length == 3 && !parts[2].isEmpty()) {
                    AssetName asset = new AssetName(parts[1], parts[2]);
                    assertThat(asset.hashCode()).isEqualTo(entry.getName().hashCode());
                    assertThat(index.find(asset)).as(entry.getName()).isEqualTo(index.find(entry.getName()));
                    assertThat(index.read(index.find(asset), asset)).isEqualTo(zip.getInputStream(entry)
                                    .readAllBytes());
                }
                assertThat(index.read(entry.getName())).isEqualTo(zip.getInputStream(entry).readAllBytes());
            }
            assertThat(index.has("assets/mod/models/thing_1.json.mcmeta")).isFalse();
            assertThat(index.has("assets/mod/models/thing_1.jso")).isFalse();
            assertThat(index.read("assets/mod/armatures/thing_1.json")).isNull();
            assertThat(index.find(new AssetName("mod", "models/thing_1.json.mcmeta"))).isEqualTo(-1);
            assertThat(index.find(new AssetName("mod", "models/thing_1.jso"))).isEqualTo(-1);
            assertThat(index.find(new AssetName("mod", "模型/thing_1.json"))).isEqualTo(-1);
        }
    }

    @Test
    void laterDuplicateWins() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            put(zip, "a.txt", "first".getBytes(UTF_8), false);
            put(zip, "b.txt", "other".getBytes(UTF_8), true);
        }
        // ZipOutputStream refuses duplicates, so one is renamed in place to the other's name
        byte[] zip = bytes.toByteArray();
        String text = new String(zip, ISO_8859_1).replace("b.txt", "a.txt");
        Path jar = dir.resolve("duplicate.jar");
        Files.write(jar, text.getBytes(ISO_8859_1));
        try (ZipIndex index = ZipIndex.open(jar); ZipFile file = new ZipFile(jar.toFile())) {
            assertThat(index).isNotNull();
            assertThat(new String(index.read("a.txt"), UTF_8))
                    .isEqualTo(new String(file.getInputStream(file.getEntry("a.txt")).readAllBytes(), UTF_8))
                    .isEqualTo("other");
        }
    }

    @Test
    void findsEntriesPastPrependedData() throws IOException {
        Path jar = dir.resolve("prepended.jar");
        try (OutputStream out = Files.newOutputStream(jar)) {
            out.write(new byte[1234]);
            try (ZipOutputStream zip = new ZipOutputStream(out)) {
                put(zip, "a.txt", "deflated".getBytes(UTF_8), false);
                put(zip, "b.txt", "stored".getBytes(UTF_8), true);
            }
        }
        try (ZipIndex index = ZipIndex.open(jar)) {
            assertThat(index).isNotNull();
            assertThat(new String(index.read("a.txt"), UTF_8)).isEqualTo("deflated");
            assertThat(new String(index.read("b.txt"), UTF_8)).isEqualTo("stored");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "META-INF/mojangcs.sf", "meta-inf/foo.sf" })
    void findsSignatures(String signature) throws IOException {
        Path jar = dir.resolve("signed.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            put(zip, signature, new byte[0], false);
        }
        try (ZipIndex index = ZipIndex.open(jar)) {
            assertThat(index).isNotNull();
            assertThat(index.signed()).isTrue();
        }
    }

}
