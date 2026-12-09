/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads zip entries into memory, bounded by the size they declare.
 * <p>
 * {@link ZipFile} does not check that an entry inflates to its declared size,
 * so a small zip can inflate one entry without limit.
 * Reads here trust the declared size only up to a ceiling, read exactly that many bytes,
 * and fail when the entry holds more or fewer.
 * <p>
 * The ceiling is 512 MiB unless {@code cleanroom.archive.maxEntryBytes} is set.
 */
public final class ZipEntries {

    public static final int MAX_BYTES = Integer.getInteger("cleanroom.archive.maxEntryBytes", 512 << 20);

    private ZipEntries() { }

    /**
     * @throws IOException if the entry declares no size or more than the ceiling or does not inflate to its declared size
     */
    public static byte[] read(ZipFile zip, ZipEntry entry) throws IOException {
        byte[] bytes = new byte[size(zip, entry)];
        try (InputStream in = zip.getInputStream(entry)) {
            if (in.readNBytes(bytes, 0, bytes.length) != bytes.length || in.read() != -1) {
                throw mismatch(zip, entry);
            }
        }
        return bytes;
    }

    /**
     * {@link #read} into {@code digest}, through {@code buffer}.
     */
    public static void digest(ZipFile zip, ZipEntry entry, MessageDigest digest, byte[] buffer) throws IOException {
        long left = size(zip, entry);
        try (InputStream in = zip.getInputStream(entry)) {
            for (int read; (read = in.read(buffer)) >= 0;) {
                left -= read;
                if (left < 0) {
                    throw mismatch(zip, entry);
                }
                digest.update(buffer, 0, read);
            }
        }
        if (left != 0) {
            throw mismatch(zip, entry);
        }
    }

    private static int size(ZipFile zip, ZipEntry entry) throws IOException {
        long size = entry.getSize();
        if (size < 0) {
            throw new IOException(zip.getName() + "!/" + entry.getName() + " declares no size");
        }
        if (size > MAX_BYTES) {
            throw new IOException(zip.getName() + "!/" + entry.getName() + " declares " + size + " bytes, over the "
                            + MAX_BYTES + " byte limit");
        }
        return (int) size;
    }

    private static IOException mismatch(ZipFile zip, ZipEntry entry) {
        return new IOException(zip.getName() + "!/" + entry.getName() + " does not inflate to its declared "
                        + entry.getSize() + " bytes");
    }

}
