/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.slf4j.Logger;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Logs each problem with a file once. Every world load prepares the same files again and would repeat them all. A
 * reload that a player asks for starts over, since they want to know what is still broken.
 */
public final class Reported {

    private static final Set<String> LINES = ConcurrentHashMap.newKeySet();

    private Reported() { }

    public static void error(Logger logger, String line) {
        if (LINES.add(line)) {
            logger.error("{}", line);
        }
    }

    public static void warn(Logger logger, String line) {
        if (LINES.add(line)) {
            logger.warn("{}", line);
        }
    }

    /**
     * Logs that a category goes on without a file, and adds the file to the reload's {@code problems}.
     */
    public static void skip(String category, Object file, Stratum source, Object reason, List<String> problems) {
        String problem = file + " from '" + source.name() + "': " + reason;
        error(CleanroomLog.strata(), "[" + category + "] Skipping " + problem);
        problems.add(problem);
    }

    static void forget() {
        LINES.clear();
    }

}
