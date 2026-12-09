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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

class PackKeyTest {

    @TempDir Path dir;

    private static SourceScan.Key key(Path jar) {
        SourceScan.Key key = Pack.key(new Source(jar, Source.Origin.MOD), null);
        assertThat(key).isNotNull();
        return key;
    }

    private static byte[] zip(int entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < entries; i++) {
                out.putNextEntry(new ZipEntry("e%05d".formatted(i)));
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static Path write(Path path, byte[] bytes) throws IOException {
        return Files.write(path, bytes);
    }

    /**
     * Renames an entry in its local header and the central directory, leaving the size and the modification time alone.
     */
    private static void rename(Path jar, String from, String to) throws IOException {
        FileTime time = Files.getLastModifiedTime(jar);
        byte[] bytes = Files.readAllBytes(jar);
        byte[] name = from.getBytes(UTF_8);
        byte[] replacement = to.getBytes(UTF_8);
        for (int at = 0; at + name.length <= bytes.length; at++) {
            if (Arrays.equals(bytes, at, at + name.length, name, 0, name.length)) {
                System.arraycopy(replacement, 0, bytes, at, replacement.length);
            }
        }
        Files.write(jar, bytes);
        Files.setLastModifiedTime(jar, time);
    }

    @Test
    void zip64KeysByItsWholeCentralDirectory() throws IOException {
        // Over 0xFFFF entries makes ZipOutputStream write Zip64 records, and a central directory past the last 64 KiB
        Path jar = write(dir.resolve("big.jar"), zip(70_000));
        SourceScan.Key before = key(jar);

        rename(jar, "e00000", "f00000");

        assertThat(key(jar).crc()).isNotEqualTo(before.crc());
    }

    @Test
    void prependedDataLeavesTheCentralDirectoryFound() throws IOException {
        byte[] zip = zip(3);
        byte[] prefixed = new byte[16 + zip.length];
        System.arraycopy(zip, 0, prefixed, 16, zip.length);
        Path jar = write(dir.resolve("prefixed.jar"), prefixed);
        SourceScan.Key before = key(jar);

        // Only an archive keyed by all of its bytes would see the prefix change
        FileTime time = Files.getLastModifiedTime(jar);
        prefixed[0] ^= (byte) 0xFF;
        Files.write(jar, prefixed);
        Files.setLastModifiedTime(jar, time);
        assertThat(key(jar)).isEqualTo(before);

        rename(jar, "e00001", "f00001");
        assertThat(key(jar).crc()).isNotEqualTo(before.crc());
    }

}
