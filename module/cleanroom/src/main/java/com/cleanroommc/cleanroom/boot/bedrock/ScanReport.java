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

import java.util.List;

/**
 * Problems in the instance's files that stop the launch,
 * such as broken files in a scan root and duplicate mod ids.
 */
public final class ScanReport extends IllegalStateException {

    private final List<String> problems;

    ScanReport(List<String> problems) {
        super("Bedrock found " + problems.size() + " problem(s) with the instance's files:\n" + String.join("\n",
                                problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }

}
