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

import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Deletes entries no launch touched since a cutoff. An entry's {@code .versions} directory, or a content key's
 * directory, carries its last use.
 */
final class Eviction {

    private Eviction() { }

    static void evict(Cache cache, Path dir, Instant cutoff) throws IOException {
        boolean content = Files.exists(dir.resolve(Cache.CONTENT), LinkOption.NOFOLLOW_LINKS);
        List<Path> children = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            stream.forEach(children::add);
        }
        for (Path child : children) {
            String name = child.getFileName().toString();
            try {
                if (!Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    // Left by a store that crashed
                    if (content && name.endsWith(".part") && unused(child, cutoff)) {
                        Files.deleteIfExists(child);
                    }
                } else if (content) {
                    if (unused(child, cutoff)) {
                        CacheRequest.exclusively(cache, Contents.lockOf(child), () -> {
                            // A launch may have taken it while this waited for the lock
                            if (unused(child, cutoff)) {
                                MoreFiles.deleteRecursively(child, RecursiveDeleteOption.ALLOW_INSECURE);
                            }
                            return null;
                        });
                    }
                } else if (name.endsWith(Cache.VERSIONS)) {
                    if (unused(child, cutoff)) {
                        CacheRequest.evict(cache, child.resolveSibling(name.substring(0,
                                        name.length() - Cache.VERSIONS.length())),
                                cutoff);
                    }
                } else {
                    evict(cache, child, cutoff);
                    // A fresh directory may be one a launch is about to fill
                    if (unused(child, cutoff)) {
                        deleteIfEmpty(child);
                    }
                }
            } catch (IOException e) {
                // Windows cannot delete open files, a later launch retries
                CleanroomLog.cache().debug("Cannot evict unused cache entry {}", child, e);
            }
        }
    }

    static boolean unused(Path dir, Instant cutoff) throws IOException {
        return Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).toInstant().isBefore(cutoff);
    }

    private static void deleteIfEmpty(Path dir) throws IOException {
        try {
            Files.delete(dir);
        } catch (DirectoryNotEmptyException | NoSuchFileException _) {
            // Still in use, or gone
        }
    }

}
