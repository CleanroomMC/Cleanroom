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

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32C;

/**
 * LWJGLY's output for every {@code org.lwjgl} class a launch defined, unchanged classes included, so a launch that
 * defines the same classes never loads LWJGLY. One file per LWJGLY jar, and an entry stands in for the merge when the
 * input has the same length and CRC.
 */
final class LwjglyCache {

    private static final int MAGIC = 0x4C57474D;
    // Part of the file name, so builds that write different layouts share the folder
    // Raise it when the layout changes
    private static final int FORMAT = 1;
    private static final String SUFFIX = ".bin";
    private static final Duration UNUSED = Duration.ofDays(30);

    private final Path file;
    // Each entry leaves once its class is defined, so merged bytes don't stay on the heap
    private final Map<String, Entry> read;
    private final Map<String, Entry> merged = new ConcurrentHashMap<>();

    private LwjglyCache(Path file, Map<String, Entry> read) {
        this.file = file;
        this.read = read;
    }

    /**
     * An unreadable file counts as empty, and the next save replaces it.
     *
     * @param key names the LWJGLY jar the file holds the output of
     */
    static LwjglyCache open(Path directory, String key) {
        Path file = directory.resolve(key + "-" + FORMAT + SUFFIX);
        return new LwjglyCache(file, new ConcurrentHashMap<>(load(file)));
    }

    private static Map<String, Entry> load(Path file) {
        Map<String, Entry> read = new HashMap<>();
        if (Files.isRegularFile(file)) {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                if (in.readInt() != MAGIC) {
                    throw new IOException("Not an LWJGLY cache");
                }
                for (int i = in.readInt(); i > 0; i--) {
                    String name = in.readUTF();
                    int length = in.readInt();
                    int crc = in.readInt();
                    int size = in.readInt();
                    if (size < -1) {
                        throw new IOException("A corrupt LWJGLY cache");
                    }
                    byte[] output = size == -1 ? null : in.readNBytes(size);
                    if (output != null && output.length != size) {
                        throw new EOFException("A truncated LWJGLY cache");
                    }
                    read.put(name, new Entry(length, crc, output));
                }
                if (in.read() != -1) {
                    throw new IOException("Trailing bytes in the LWJGLY cache");
                }
            } catch (IOException e) {
                read.clear();
            }
        }
        return read;
    }

    private static int crc(byte[] bytes) {
        CRC32C crc = new CRC32C();
        crc.update(bytes);
        return (int) crc.getValue();
    }

    /**
     * @return what LWJGLY gave for {@code input} in an earlier launch, {@code input} itself when it changed nothing,
     *     or null when no launch merged this input
     */
    byte[] get(String name, byte[] input) {
        Entry entry = read.get(name);
        if (entry == null || entry.length != input.length || entry.crc != crc(input)) {
            return null;
        }
        read.remove(name);
        return entry.output == null ? input : entry.output;
    }

    void put(String name, byte[] input, byte[] output) {
        merged.put(name, new Entry(input.length, crc(input), Arrays.equals(input, output) ? null : output));
    }

    /**
     * Writes when a merge ran, keeping what earlier launches merged and this one didn't define. Files of other LWJGLY
     * jars go once no instance wrote them for a month.
     */
    void save() throws IOException {
        if (merged.isEmpty()) {
            return;
        }
        // Read again, so what another instance saved since this one started stays
        Map<String, Entry> all = load(file);
        all.putAll(merged);
        Files.createDirectories(file.getParent());
        Path temp = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        try {
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                out.writeInt(MAGIC);
                out.writeInt(all.size());
                for (Map.Entry<String, Entry> each : all.entrySet()) {
                    Entry entry = each.getValue();
                    out.writeUTF(each.getKey());
                    out.writeInt(entry.length);
                    out.writeInt(entry.crc);
                    out.writeInt(entry.output == null ? -1 : entry.output.length);
                    if (entry.output != null) {
                        out.write(entry.output);
                    }
                }
            }
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        Instant cutoff = Instant.now().minus(UNUSED);
        try (DirectoryStream<Path> others = Files.newDirectoryStream(file.getParent(), "*" + SUFFIX)) {
            for (Path other : others) {
                if (!other.equals(file) && Files.getLastModifiedTime(other).toInstant().isBefore(cutoff)) {
                    Files.deleteIfExists(other);
                }
            }
        }
    }

    private record Entry(int length, int crc, byte[] output) { }

}
