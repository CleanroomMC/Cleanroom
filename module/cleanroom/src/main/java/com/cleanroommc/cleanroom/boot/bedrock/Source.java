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

import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A jar, a zip, or a set of directories read as one, such as a dev source set's classes and resources.
 *
 * @param path     the archive, or the first directory in lookup order
 * @param rest     the directories after {@code path} in lookup order, empty for almost every source
 * @param origin   decides which source keeps a class that several hold
 * @param parent   the source a {@link Origin#NESTED} jar was extracted from, or a dev jar is listed under
 * @param nest     what a nested jar's parent says of it
 */
public record Source(Path path, List<Path> rest, Origin origin, @Nullable Source parent, @Nullable Nest nest) {

    public Source {
        rest = List.copyOf(rest);
    }

    public Source(Path path, Origin origin) {
        this(path, List.of(), origin, null, null);
    }

    public Source(Path path, Origin origin, @Nullable Source parent, @Nullable Nest nest) {
        this(path, List.of(), origin, parent, nest);
    }

    /**
     * A nested jar's identity, from its {@code .meta} sidecar or its own manifest.
     */
    public @Nullable MavenArtifact artifact() {
        return nest == null ? null : nest.artifact();
    }

    public List<Path> paths() {
        return rest.isEmpty() ? List.of(path) : Stream.concat(Stream.of(path), rest.stream()).toList();
    }

    @Override
    public String toString() {
        return rest.isEmpty()
                ? path.toString()
                : paths().stream().map(Path::toString).collect(Collectors.joining(" + "));
    }

    public enum Origin {

        /**
         * Classpath, holding Minecraft, Forge and Cleanroom and libraries denoted in the version manifest
         */
        GAME,
        /**
         * Scan root or {@code --mods}
         */
        MOD,
        /**
         * A jar a mod nests, by Jar-in-Jar or its {@code ContainedDeps}, or a dev jar a build lists as nested
         */
        NESTED,
        /**
         * A world, global or resource pack Strata opens after the scan. It never loads classes
         */
        PACK

    }

    /**
     * @param artifact   from the sidecar's {@code Maven-Artifact}, else the jar's own manifest
     * @param range      the sidecar's {@code Version-Range}, the Maven range the parent accepts for this jar's key
     * @param requiredBy the sidecar's {@code Required-By}, Maven keys and the outer project's {@code group:name}
     * @param jij        whether the jar sits under {@code META-INF/jij/} or a build's dev list, which only libraries may
     */
    public record Nest(@Nullable MavenArtifact artifact, @Nullable String range, List<String> requiredBy, boolean jij) {

        public Nest {
            requiredBy = List.copyOf(requiredBy);
        }

    }

}
