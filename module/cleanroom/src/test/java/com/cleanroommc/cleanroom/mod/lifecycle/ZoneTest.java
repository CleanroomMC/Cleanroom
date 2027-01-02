/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod.lifecycle;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZoneTest {

    private static final Pass<Void> PASS = Pass.of("pass", Void.class);

    private final ModDescriptor first = mod("first");
    private final ModDescriptor second = mod("second");
    private final Zone zone = new Zone("things", "loading ends");
    private final List<String> things = new ArrayList<>();

    private static ModDescriptor mod(String id) {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(("{\"id\": \"" + id + "\", \"name\": \"" + id
                        + "\", \"version\": \"1\"}").getBytes(UTF_8),
                ModDescriptor.MOD_FILE, "test", problems);
        assertThat(problems).isEmpty();
        return mod;
    }

    @Test
    void aStrictWriteToAFrozenZoneThrows() {
        zone.freeze();
        ModLifecycle lifecycle = lifecycle(false);
        lifecycle.unit(PASS, first, _ -> write(zone, "late"));

        assertThatThrownBy(() -> lifecycle.run(PASS, null))
                .cause()
                .isInstanceOf(PhaseViolation.class)
                .hasMessageContaining("Mod 'first' wrote things")
                .hasMessageContaining("until loading ends");
        assertThat(things).isEmpty();
    }

    @Test
    void aLenientWriteToAFrozenZoneGoesThroughAndIsReported() {
        Zone late = new Zone("late things", "loading ends");
        late.freeze();
        ModLifecycle lifecycle = lifecycle(true);
        lifecycle.unit(PASS, second, _ -> write(late, "second"));

        lifecycle.run(PASS, null);
        write(late, "outside");

        assertThat(things).containsExactly("second", "outside");
        assertThat(Zone.report())
                .anySatisfy(line -> assertThat(line).startsWith("second: ").contains("late things (1)"))
                .anySatisfy(line -> assertThat(line).startsWith("unknown: ").contains("late things (1)"));
    }

    private void write(Zone into, String thing) {
        into.write();
        things.add(thing);
    }

    private ModLifecycle lifecycle(boolean lenient) {
        ModLifecycle lifecycle = new ModLifecycle();
        lifecycle.pass(PASS);
        lifecycle.order(List.of(first, second));
        lifecycle.lenient(_ -> lenient);
        return lifecycle;
    }

}
