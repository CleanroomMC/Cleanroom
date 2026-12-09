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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModLifecycleTest {

    private static final Pass<String> HOST = Pass.of("host", String.class);
    private static final Pass<String> RIDER = Pass.of("rider", String.class);
    private static final Pass<Void> NEXT = Pass.of("next", Void.class);
    private static final Pass<Void> OUTSIDE = Pass.of("outside", Void.class);

    private final ModDescriptor a = mod("alpha");
    private final ModDescriptor b = mod("beta", "alpha");
    private final ModDescriptor c = mod("gamma");
    private final List<String> ran = new ArrayList<>();

    private static ModDescriptor mod(String id, String... requires) {
        StringBuilder json = new StringBuilder("{\"id\": \"" + id + "\", \"name\": \"" + id
                        + "\", \"version\": \"1\", \"requires\": {");
        for (int i = 0; i < requires.length; i++) {
            json.append(i == 0 ? "" : ", ").append('"').append(requires[i]).append("\": \"*\"");
        }
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(json.append("}}").toString().getBytes(UTF_8), ModDescriptor.MOD_FILE,
                "test", problems);
        assertThat(problems).isEmpty();
        return mod;
    }

    @Test
    void eachModsTurnRunsItsHostUnitsThenTheRiders() {
        ModLifecycle lifecycle = lifecycle(a, b, c);
        unit(lifecycle, RIDER, b);
        unit(lifecycle, HOST, b);
        unit(lifecycle, HOST, a);
        unit(lifecycle, RIDER, a);
        unit(lifecycle, HOST, a);

        lifecycle.run(HOST, "p");

        assertThat(ran).containsExactly("alpha host p", "alpha host p", "alpha rider p for alpha", "beta host p",
                "beta rider p for beta");
        assertThat(lifecycle.reached(HOST)).isTrue();
        assertThat(lifecycle.reached(RIDER)).isTrue();
        assertThat(lifecycle.reached(NEXT)).isFalse();
        assertThat(lifecycle.reached(c, RIDER)).isTrue();
        assertThat(lifecycle.reached(c, NEXT)).isFalse();
        assertThat(lifecycle.running()).isNull();
    }

    @Test
    void aFailedModAndTheModsThatRequireItGetNoMoreTurns() {
        ModLifecycle lifecycle = lifecycle(a, b, c);
        IllegalStateException broken = new IllegalStateException("broken");
        lifecycle.unit(HOST, a, _ -> {
            throw broken;
        });
        unit(lifecycle, HOST, b);
        unit(lifecycle, HOST, c);
        lifecycle.unit(NEXT, a, _ -> ran.add("alpha next"));
        lifecycle.unit(NEXT, b, _ -> ran.add("beta next"));
        lifecycle.unit(NEXT, c, _ -> ran.add("gamma next"));

        assertThatThrownBy(() -> lifecycle.run(HOST, "p")).isInstanceOfSatisfying(ModFailure.class, failure -> {
            assertThat(failure.mod()).isEqualTo(a);
            assertThat(failure.pass()).isEqualTo(HOST);
        }).hasCause(broken);
        lifecycle.run(NEXT, null);

        assertThat(ran).containsExactly("gamma host p", "gamma next");
        assertThat(lifecycle.errored(a)).isTrue();
        assertThat(lifecycle.errored(b)).isTrue();
        assertThat(lifecycle.errored(c)).isFalse();
        assertThat(lifecycle.reached(HOST)).isFalse();
        assertThat(lifecycle.reached(c, HOST)).isTrue();
        assertThat(lifecycle.reached(a, HOST)).isFalse();
    }

    @Test
    void aNestedTriggerSeesNewListenersWithoutReplayingEarlierTurns() {
        ModLifecycle lifecycle = lifecycle(a, b, c);
        Pass<String> pass = Pass.of("custom", String.class);
        lifecycle.unit(pass, b, value -> {
            ran.add("b " + value);
            if (value.equals("outer")) {
                lifecycle.unit(pass, a, v -> ran.add("a " + v));
                lifecycle.unit(pass, b, v -> ran.add("more " + v));
                lifecycle.unit(pass, c, v -> ran.add("c " + v));
                lifecycle.run(pass, "inner");
                assertThat(lifecycle.activeMod()).isSameAs(b);
            }
        });

        lifecycle.run(pass, "outer");
        assertThat(ran).containsExactly("b outer", "a inner", "b inner", "more inner", "c inner", "more outer",
                "c outer");
    }

    @Test
    void concurrentTriggersSeeChangesBeforeTheNextTurn() throws Exception {
        ModLifecycle lifecycle = lifecycle(a, b, c);
        AtomicInteger calls = new AtomicInteger();
        Runnable remove = lifecycle.unit(OUTSIDE, c, _ -> calls.addAndGet(100));
        try (var workers = Executors.newFixedThreadPool(4)) {
            var ready = new CountDownLatch(4);
            var resume = new CountDownLatch(1);
            lifecycle.unit(OUTSIDE, a, _ -> {
                ready.countDown();
                try {
                    resume.await();
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            });
            var runs = IntStream.range(0, 4).mapToObj(_ -> workers.submit(() -> lifecycle.run(OUTSIDE, null))).toList();
            try {
                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                remove.run();
                lifecycle.unit(OUTSIDE, b, _ -> calls.incrementAndGet());
            } finally {
                resume.countDown();
            }
            for (var run : runs) {
                run.get();
            }
        }
        assertThat(calls.get()).isEqualTo(4);
    }

    private ModLifecycle lifecycle(ModDescriptor... order) {
        ModLifecycle lifecycle = new ModLifecycle();
        lifecycle.pass(HOST);
        lifecycle.pass(NEXT);
        lifecycle.derive(RIDER, HOST, (payload, mod) -> payload + " for " + mod.id());
        lifecycle.order(List.of(order));
        return lifecycle;
    }

    private void unit(ModLifecycle lifecycle, Pass<String> pass, ModDescriptor mod) {
        lifecycle.unit(pass, mod, payload -> ran.add(mod.id() + " " + pass + " " + payload));
    }

}
