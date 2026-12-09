/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.other;

import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Event.Subscribe;

import java.util.ArrayList;
import java.util.List;

public class PackagePrivateBase {

    public final List<String> trace = new ArrayList<>();

    @Subscribe
    void on(Ping event) {
        trace.add("base");
    }

    public record Ping() implements Event { }

}
