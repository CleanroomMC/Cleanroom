/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.archive;

import com.cleanroommc.cleanroom.util.ZipEntries;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThatIOException;

public class ZipEntriesTest {

    private static final byte[] JSON = "{\"a\": 1}".getBytes(UTF_8);

    @TempDir Path root;

    private static byte[] read(Path path) throws IOException {
        try (ZipFile zip = new ZipFile(path.toFile())) {
            return ZipEntries.read(zip, zip.getEntry("x.json"));
        }
    }

    /**
     * Rewrites the entry's uncompressed size in the central directory, which is where {@link ZipFile} reads it from.
     */
    private static void declare(Path path, long size) throws IOException {
        ByteBuffer zip = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        int endOfCentralDirectory = zip.capacity() - 22;
        int centralDirectory = zip.getInt(endOfCentralDirectory + 16);
        zip.putInt(centralDirectory + 24, (int) size);
        Files.write(path, zip.array());
    }

    @Test
    void refusesEntryInflatingPastDeclaredSize() throws IOException {
        Path zip = zip(ZipEntry.DEFLATED, new byte[4 << 20]);
        declare(zip, 16);
        assertThatIOException().isThrownBy(() -> read(zip)).withMessageContaining("does not inflate");
    }

    @Test
    void refusesDeclaredSizeOverLimit() throws IOException {
        Path zip = zip(ZipEntry.DEFLATED, JSON);
        declare(zip, (512L << 20) + 1);
        assertThatIOException().isThrownBy(() -> read(zip)).withMessageContaining("limit");
    }

    private Path zip(int method, byte[] content) throws IOException {
        Path path = root.resolve("test.zip");
        ZipEntry entry = new ZipEntry("x.json");
        entry.setMethod(method);
        if (method == ZipEntry.STORED) {
            CRC32 crc = new CRC32();
            crc.update(content);
            entry.setSize(content.length);
            entry.setCrc(crc.getValue());
        }
        try (OutputStream out = Files.newOutputStream(path); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(entry);
            zip.write(content);
            zip.closeEntry();
        }
        return path;
    }

}
