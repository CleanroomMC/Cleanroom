/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.crash;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * What a digester makes of a crash. Across digesters the first headline leads, and advice, blame and problems add up.
 *
 * @param headline the reason in plain words, or null to keep the one Cleanroom derives from the stack trace
 * @param advice   what the player can do about it
 * @param blame    ids of the mods at fault, which lead the suspects
 * @param problems when not empty, the player sees these problems in place of the crash, and the report keeps the rest
 */
public record CrashDigest(@Nullable String headline, List<String> advice, List<String> blame, List<String> problems) {

    public static final CrashDigest NONE = new CrashDigest(null, List.of(), List.of(), List.of());

    public CrashDigest {
        advice = List.copyOf(advice);
        blame = List.copyOf(blame);
        problems = List.copyOf(problems);
    }

    public static CrashDigest explain(String headline, String... advice) {
        return new CrashDigest(headline, List.of(advice), List.of(), List.of());
    }

    /**
     * Shows the crash as problems, the way a scan report shows them.
     */
    public static CrashDigest reframe(String... problems) {
        return new CrashDigest(null, List.of(), List.of(), List.of(problems));
    }

    public CrashDigest blaming(String... ids) {
        List<String> blame = new ArrayList<>(this.blame);
        blame.addAll(List.of(ids));
        return new CrashDigest(headline, advice, blame, problems);
    }

    CrashDigest blaming(Crash.@Nullable Suspect mod) {
        return mod == null ? this : blaming(mod.mod().id());
    }

    CrashDigest and(CrashDigest next) {
        List<String> advice = new ArrayList<>(this.advice);
        advice.addAll(next.advice);
        LinkedHashSet<String> blame = new LinkedHashSet<>(this.blame);
        blame.addAll(next.blame);
        List<String> problems = new ArrayList<>(this.problems);
        problems.addAll(next.problems);
        return new CrashDigest(headline != null ? headline : next.headline, advice, List.copyOf(blame), problems);
    }

}
