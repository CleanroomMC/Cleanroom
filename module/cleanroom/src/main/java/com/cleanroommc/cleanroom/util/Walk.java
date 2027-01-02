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
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Stream;

/**
 * {@link Files#walk} through symbolic links, since players link mods and packs in from shared stores. A link back
 * into a folder above it is skipped with a warning.
 */
public final class Walk {

    private Walk() { }

    public static Stream<Path> walk(Path root) throws IOException {
        return walk(root, Integer.MAX_VALUE);
    }

    public static Stream<Path> walk(Path root, int depth) throws IOException {
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(root, EnumSet.of(FileVisitOption.FOLLOW_LINKS), depth, new SimpleFileVisitor<>() {

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                out.add(dir);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                out.add(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                if (e instanceof FileSystemLoopException) {
                    CleanroomLog.bedrock().warn("Skipping {}, because it links back into a folder above it", file);
                    return FileVisitResult.CONTINUE;
                }
                if (e instanceof NoSuchFileException && !file.equals(root)) {
                    CleanroomLog.bedrock().warn("Skipping {}, because its link target does not exist", file);
                    return FileVisitResult.CONTINUE;
                }
                throw e;
            }

        });
        return out.stream();
    }

}
