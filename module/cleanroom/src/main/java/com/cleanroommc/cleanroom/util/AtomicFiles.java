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

import org.apache.commons.io.function.IOConsumer;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Puts files in place whole, so no reader and no crash leaves half of one.
 */
public final class AtomicFiles {

    private AtomicFiles() { }

    /**
     * Writes through a temporary file beside the target, then moves it into place.
     * The writer creates the temporary file, so it gets the usual permissions rather
     * than a temporary file's owner-only ones.
     */
    public static void write(Path target, IOConsumer<Path> writer) throws IOException {
        Path parent = Files.createDirectories(target.toAbsolutePath().getParent());
        Path temp = parent.resolve(target.getFileName() + "." + UUID.randomUUID() + ".part");
        try {
            writer.accept(temp);
            move(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Replaces {@code target}, in one step where the file system can.
     */
    public static void move(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

}
