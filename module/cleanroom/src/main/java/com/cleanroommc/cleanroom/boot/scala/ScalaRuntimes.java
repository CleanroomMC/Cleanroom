/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.scala;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Gives a scan the Scala its mods need. Bedrock works out what each jar uses, and whoever starts the scan says where the
 * runtimes and the rewritten jars come from.
 */
@FunctionalInterface
public interface ScalaRuntimes {

    String MOD_ID = "scala";
    /**
     * The id of the retired Scalar and Scalar Legacy mods, which mods written in Scala 3 and 2 still depend on
     */
    String SCALAR_ID = "scalar";

    /**
     * Whether Scala loads even without a mod that needs it, as a buildscript's {@code scala = true} asks.
     */
    static boolean forced() {
        return Boolean.getBoolean("cleanroom.scala");
    }

    /**
     * Fetches the runtimes the jars need and rewrites the jars that link against Scala 2.11.
     *
     * @param hasScala whether a source already holds {@code scala/Predef}
     * @param config   whether a source references Typesafe Config and none holds it
     */
    Provided provide(List<Jar> jars, boolean hasScala, boolean config);

    /**
     * A jar may hold several kinds of classes, and takes the highest kind among modern, legacy, linked and shim.
     *
     * @param modern    written in Scala 2.13 or 3
     * @param legacy    written in Scala 2.11
     * @param linked    Java that calls into Scala 2 mods
     * @param shim      Java that imported Scala or akka by accident, fully covered by Cleanroom's shims
     * @param swappable whether the jar can be rewritten, which a jar on the classpath or a directory can't
     */
    record Jar(Path path,
            boolean modern,
            boolean legacy,
            boolean linked,
            boolean shim,
            List<String> modIds,
            List<String> dependencies,
            boolean swappable) { }

    /**
     * @param runtimes  the runtimes to add as sources
     * @param rewritten each rewritten jar, by the jar it replaces
     */
    record Provided(List<Path> runtimes, Map<Path, Path> rewritten) { }

}
