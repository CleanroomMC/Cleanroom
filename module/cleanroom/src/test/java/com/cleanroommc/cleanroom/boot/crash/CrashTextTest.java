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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CrashTextTest {

    private static String write(Throwable failure) {
        return new CrashText(new Crash(failure, "Loading mods", null, false, true), CrashDigest.NONE, "test").write();
    }

    /**
     * Several mods fail in one loading step, and the first one carries the others.
     */
    @Test
    void showsWhatOtherModsThrewInTheSameStep() {
        RuntimeException first = new RuntimeException("first mod", new IllegalStateException("first cause"));
        RuntimeException second = new RuntimeException("second mod", new IllegalArgumentException("second cause"));
        RuntimeException third = new RuntimeException("third mod");
        first.addSuppressed(second);
        first.addSuppressed(third);
        // A loop back to a throwable the report already shows
        third.addSuppressed(first);

        String text = write(first);

        assertThat(text).containsSubsequence("first cause", "first mod", "also thrown", "second cause", "second mod",
                "also thrown", "third mod");
        assertThat(text.split("also thrown", -1)).hasSize(3);
        assertThat(write(new RuntimeException("alone"))).doesNotContain("also thrown");
    }

}
