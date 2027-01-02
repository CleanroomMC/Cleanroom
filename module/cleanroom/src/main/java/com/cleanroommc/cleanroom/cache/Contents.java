/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.cache;

import com.cleanroommc.cleanroom.util.AtomicFiles;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.apache.commons.io.function.IOSupplier;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;

/**
 * Files at {@code <key>/<name>}, where the key is a hash of the content, so they never change and need no metadata.
 * A stored file's modified time is a fixed stamp offset by its CRC-32 in milliseconds, so checking one against an
 * expected size and CRC-32 reads only its attributes. A file without the stamp, such as one edited by hand or on a file
 * system too coarse to keep it, is read to check its CRC-32. The key's directory is touched on its first use in a
 * process, then daily.
 */
final class Contents {

    private static final long STAMP = 946684800000L;
    private static final ObjSet<Path> TOUCHED = ObjSet.concurrent();
    private static final Executor DAILY = CompletableFuture.delayedExecutor(1, TimeUnit.DAYS);

    static {
        DAILY.execute(Contents::retouch);
    }

    private Contents() { }

    static @Nullable Path stored(Cache cache, String key, String name, long size, long crc) throws IOException {
        Path file = file(cache, key, name);
        if (!holds(file, size, crc)) {
            return null;
        }
        // Eviction holds the same lock, so the key can't go between this check and the touch
        return CacheRequest.exclusively(cache, lockOf(file.getParent()), () -> {
            if (!holds(file, size, crc)) {
                return null;
            }
            touch(file.getParent());
            return file;
        });
    }

    static Path store(Cache cache, @Nullable String key, String name, long size, long crc,
            IOSupplier<InputStream> content) throws IOException {
        if (key != null) {
            Path stored = stored(cache, key, name, size, crc);
            if (stored != null) {
                return stored;
            }
        }
        Path root = cache.root();
        cache.checkLinks(root);
        Files.createDirectories(root);
        try {
            Files.createFile(root.resolve(Cache.CONTENT));
        } catch (FileAlreadyExistsException _) {
            // An earlier store marked the root
        }
        MessageDigest digest = key == null ? Digests.sha256() : null;
        Path temp = Files.createTempFile(root, "store", ".part");
        try {
            CRC32 actual = new CRC32();
            InputStream checked = new CheckedInputStream(content.get(), actual);
            try (InputStream in = digest == null ? checked : new DigestInputStream(checked, digest)) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            if (actual.getValue() != crc) {
                throw new IOException("The content of " + name + " does not match its CRC-32");
            }
            Path file = file(cache, digest == null ? key : HexFormat.of().formatHex(digest.digest()), name);
            return CacheRequest.exclusively(cache, lockOf(file.getParent()), () -> {
                Files.createDirectories(file.getParent());
                try {
                    if (!holds(file, size, crc)) {
                        AtomicFiles.move(temp, file);

                        // Stamped once moved, since eviction takes an old .part file for a crashed store's
                        Files.setLastModifiedTime(file, stamp(crc));
                    }
                } catch (FileSystemException e) {
                    // Windows refuses to replace a file another launch has mapped, after storing the same content
                    if (!holds(file, size, crc)) {
                        throw e;
                    }
                }
                touch(file.getParent());
                return file;
            });
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * What a key's directory is locked through, one of a few per root, since a lock file per key would outlive it.
     */
    static Path lockOf(Path dir) {
        return dir.resolveSibling("shard-" + (dir.getFileName().toString().hashCode() & 15));
    }

    static void touch(Path dir) {
        if (TOUCHED.add(dir)) {
            refresh(dir);
        }
    }

    /**
     * Keeps what a long running process uses from going stale, so another launch doesn't evict it.
     */
    private static void retouch() {
        TOUCHED.forEach(Contents::refresh);
        DAILY.execute(Contents::retouch);
    }

    private static void refresh(Path dir) {
        try {
            Files.setLastModifiedTime(dir, FileTime.from(Instant.now()));
        } catch (IOException e) {
            CleanroomLog.cache().debug("Cannot touch cache directory {}", dir, e);
        }
    }

    private static Path file(Cache cache, String key, String name) throws IOException {
        if (name.indexOf('/') >= 0 || key.indexOf('/') >= 0) {
            throw new IllegalArgumentException("Not a single path segment: " + key + "/" + name);
        }
        Path file = cache.entry(key + "/" + name);
        cache.checkLinks(file);
        return file;
    }

    private static boolean holds(Path file, long size, long crc) throws IOException {
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return false;
        }
        if (!attributes.isRegularFile() || attributes.size() != size) {
            return false;
        }
        if (attributes.lastModifiedTime().equals(stamp(crc))) {
            return true;
        }
        CRC32 actual = new CRC32();
        try (InputStream in = new CheckedInputStream(Files.newInputStream(file), actual)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        if (actual.getValue() != crc) {
            return false;
        }
        try {
            Files.setLastModifiedTime(file, stamp(crc));
        } catch (IOException e) {
            CleanroomLog.cache().debug("Couldn't stamp {}, so its CRC-32 is checked again next launch", file, e);
        }
        return true;
    }

    private static FileTime stamp(long crc) {
        return FileTime.fromMillis(STAMP + crc);
    }

}
