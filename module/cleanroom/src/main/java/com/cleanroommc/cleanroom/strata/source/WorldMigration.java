/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.util.CleanroomLog;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Moves a pre-Strata world's files from {@code <world>/data/<category>/<ns>/} to the per-world override
 * {@code <world>/strata/legacy/data/<ns>/<category>/}, lowercased as the 1.12 loaders read them. The game's saved data
 * beside them stays where it is.
 * <p>
 * The override holds neither {@code pack.mcmeta} nor {@code stratum.json}, so it counts as Strata-aware and is read at
 * the new layout. A migrated advancement with a {@code conditions} member then loads only when Strata's conditions
 * hold, where 1.12 ignored that member in a world. No {@code _factories.json} applies to it.
 */
public final class WorldMigration {

    public static final String PACK = "legacy";

    private WorldMigration() { }

    /**
     * A file whose target already holds the same bytes was moved before, so it is deleted. A file whose target differs
     * stays where it is, and so does a file whose move fails. Neither is read. A category folder that is a symbolic link
     * stays too, since its files may belong to something else.
     *
     * @param data   {@code <world>/data/}
     * @param target {@code <world>/strata/legacy/data/}
     * @return how many files moved
     */
    public static int migrate(Path data, Path target, Collection<String> categories) {
        int moved = 0;
        for (String category : categories) {
            Path from = data.resolve(category);
            if (Files.isSymbolicLink(from)) {
                CleanroomLog.strata().warn("Leaving linked folder {} in place, so it isn't read", from);
                continue;
            }
            if (!Files.isDirectory(from)) {
                continue;
            }
            try {
                List<Path> files = new java.util.ArrayList<>();
                List<Path> dirs = new java.util.ArrayList<>();
                try (Stream<Path> walk = Files.walk(from)) {
                    walk.forEach(entry -> {
                        if (Files.isSymbolicLink(entry)) {
                            if (from.relativize(entry).getNameCount() > 1) {
                                CleanroomLog.strata().warn("Leaving link {} in place, so it isn't read", entry);
                            }
                            return;
                        }
                        if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                            dirs.add(entry);
                        } else if (from.relativize(entry).getNameCount() > 1
                                && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                            files.add(entry);
                        }
                    });
                }
                for (Path file : files) {
                    Path relative = from.relativize(file);
                    String namespace = relative.getName(0).toString().toLowerCase(Locale.ROOT);
                    String path = relative.subpath(1, relative.getNameCount())
                            .toString()
                            .replace(file.getFileSystem().getSeparator(), "/")
                            .toLowerCase(Locale.ROOT);
                    Path to = target.resolve(namespace).resolve(category).resolve(path);
                    if (Files.exists(to)) {
                        try {
                            if (Files.mismatch(file, to) == -1) {
                                Files.delete(file);
                                continue;
                            }
                        } catch (IOException e) {
                            CleanroomLog.strata().error("Couldn't compare {} with {}: {}", file, to, e.toString());
                        }
                        CleanroomLog.strata()
                                .warn("Leaving {} in place, because a different {} already exists, so it isn't read",
                                        file, to);
                        continue;
                    }
                    try {
                        Files.createDirectories(to.getParent());
                        Files.move(file, to);
                        moved++;
                    } catch (IOException e) {
                        CleanroomLog.strata()
                                .error("Couldn't move {} to {}, so it isn't read until it moves: {}", file, to,
                                        e.toString());
                    }
                }
                dirs.sort(Comparator.reverseOrder());
                for (Path dir : dirs) {
                    try {
                        Files.delete(dir);
                    } catch (DirectoryNotEmptyException _) {
                        // Holds a file that stayed
                    }
                }
            } catch (IOException | UncheckedIOException e) {
                CleanroomLog.strata()
                        .error("Couldn't move {} to {}, so what is left there isn't read until it moves: {}", from,
                                target, e.toString());
            }
        }
        if (moved > 0) {
            CleanroomLog.strata().info("Moved {} world file(s) from {} to {}", moved, data, target);
        }
        return moved;
    }

}
