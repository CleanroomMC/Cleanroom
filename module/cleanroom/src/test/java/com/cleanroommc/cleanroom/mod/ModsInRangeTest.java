/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ModsInRangeTest {

    @Test
    void aBareVersionMatchesOnlyItself() {
        assertThat(Mods.inRange("2.0", "1.0")).isFalse();
        assertThat(Mods.inRange("1.0", "1.0")).isTrue();
        assertThat(Mods.inRange("1.0.0", "1.0")).isTrue();
    }

}
