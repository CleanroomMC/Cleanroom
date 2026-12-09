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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.Identifier;

import org.junit.jupiter.api.Test;

import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.LoaderExceptionModCrash;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.LoaderState.ModState;
import net.minecraftforge.fml.common.ModContainer;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class ForgeLifecycleTest {

    static CleanroomModContainer container(String id) {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(("{\"id\": \"" + id + "\", \"version\": \"1\", \"name\": \"" + id
                        + "\"}").getBytes(UTF_8),
                ModDescriptor.MOD_FILE, "test", problems);
        assertThat(problems).isEmpty();
        File jar = new File(id + ".jar");
        return new CleanroomModContainer(mod, new ModSource(jar, jar));
    }

    /**
     * Waits for the other thread's listener, so both dispatches have set their active mod before either reads it.
     */
    private static String overlap(CyclicBarrier together) {
        try {
            together.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        ModHandle active = Mods.active();
        return active == null ? "nothing" : active.descriptor().id();
    }

    @Test
    void overlappingTriggersKeepTheirOwnActiveMod() throws Exception {
        CleanroomModContainer first = container("first");
        CleanroomModContainer second = container("second");
        Milestone<Void> one = Milestone.mod(new Identifier("first", "one"), Void.class);
        Milestone<Void> two = Milestone.mod(new Identifier("second", "two"), Void.class);
        CyclicBarrier together = new CyclicBarrier(2);
        Queue<String> seen = new ConcurrentLinkedQueue<>();
        Queue<ModContainer> mirrored = new ConcurrentLinkedQueue<>();
        ForgeLifecycle lifecycle = new ForgeLifecycle(null, mod -> {
            if (mod != null) {
                mirrored.add(mod);
            }
        });
        first.listen(one, _ -> seen.add("first saw " + overlap(together)));
        second.listen(two, _ -> seen.add("second saw " + overlap(together)));
        lifecycle.sorted(List.of(first, second));
        Mods.identified = true;
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> a = threads.submit(() -> lifecycle.trigger(one, null));
            Future<?> b = threads.submit(() -> lifecycle.trigger(two, null));
            a.get(10, TimeUnit.SECONDS);
            b.get(10, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
            Mods.identified = false;
        }

        assertThat(seen).containsExactlyInAnyOrder("first saw first", "second saw second");
        assertThat(mirrored).isEmpty();
        assertThat(lifecycle.dispatching()).isNull();
    }

    @Test
    void amendersRunInLoadOrderAfterEarlierPostInit() {
        CleanroomModContainer first = container("first");
        CleanroomModContainer second = container("second");
        CleanroomModContainer third = container("third");
        List<String> seen = new ArrayList<>();
        ForgeLifecycle lifecycle = new ForgeLifecycle(null, _ -> { });
        third.amend(Zones.ORE_DICTIONARY, () -> seen.add("third amends"));
        second.listen(ForgeLifecycle.POST_INIT, _ -> seen.add("second postInit"));
        first.listen(ForgeLifecycle.POST_INIT, _ -> seen.add("first postInit"));
        first.amend(Zones.SMELTING, () -> seen.add("first amends"));
        lifecycle.sorted(List.of(first, second, third));

        lifecycle.run(LaunchPasses.LATE_AMEND, null);

        assertThat(seen).containsExactly("first amends", "first postInit", "second postInit", "third amends");
    }

    @Test
    void aRunMirrorsIntoTheShell() {
        CleanroomModContainer mod = container("mirrored");
        Milestone<Void> milestone = Milestone.mod(new Identifier("mirrored", "go"), Void.class);
        List<ModContainer> mirrored = new ArrayList<>();
        ForgeLifecycle lifecycle = new ForgeLifecycle(null, mirrored::add);
        mod.listen(milestone, _ -> { });
        lifecycle.sorted(List.of(mod));

        lifecycle.run(milestone, null);

        assertThat(mirrored).containsExactly(mod, null);
    }

    @Test
    void forgeStatesFollowThePassesByTable() {
        CleanroomModContainer mod = container("states");
        List<String> seen = new ArrayList<>();
        ForgeLifecycle lifecycle = new ForgeLifecycle(null, _ -> { });
        mod.listen(Milestone.MODS, _ -> seen.add(lifecycle.state() + " " + lifecycle.state(mod).name()));
        lifecycle.scheduler()
                .unit(Milestone.SERVER_CLOSED, mod.descriptor(), _ -> seen.add(lifecycle.state().toString()));
        lifecycle.sorted(List.of(mod));
        assertThat(lifecycle.state()).isEqualTo(LoaderState.LOADING);

        lifecycle.run(Milestone.MODS, null);
        assertThat(lifecycle.state()).isEqualTo(LoaderState.PREINITIALIZATION);
        assertThat(lifecycle.state(mod)).isEqualTo(ModState.PREINITIALIZED);
        lifecycle.earlyRegistriesFired();
        assertThat(lifecycle.state()).isEqualTo(LoaderState.INITIALIZATION);
        lifecycle.run(Milestone.OBJECTS, null);
        assertThat(lifecycle.state()).isEqualTo(LoaderState.POSTINITIALIZATION);
        lifecycle.run(Milestone.LOADED, null);
        assertThat(lifecycle.state()).isEqualTo(LoaderState.AVAILABLE);
        assertThat(lifecycle.hasReachedState(LoaderState.POSTINITIALIZATION)).isTrue();
        lifecycle.run(Milestone.SERVER_CLOSED, mock(MinecraftServer.class));

        assertThat(seen).containsExactly("PREINITIALIZATION LOADED", "SERVER_STOPPING");
        assertThat(lifecycle.state()).isEqualTo(LoaderState.AVAILABLE);
        assertThat(lifecycle.state(mod)).isEqualTo(ModState.AVAILABLE);
    }

    @Test
    void aFailedUnitBecomesForgesCrashAndErrorsTheMod() {
        CleanroomModContainer mod = container("broken");
        IllegalStateException broken = new IllegalStateException("broken");
        ForgeLifecycle lifecycle = new ForgeLifecycle(null, _ -> { });
        mod.listen(Milestone.MODS, _ -> {
            throw broken;
        });
        lifecycle.sorted(List.of(mod));

        assertThatThrownBy(() -> lifecycle.run(Milestone.MODS, null))
                .isInstanceOf(LoaderExceptionModCrash.class)
                .hasMessageContaining("(broken)")
                .hasCause(broken);
        assertThat(lifecycle.state(mod)).isEqualTo(ModState.ERRORED);
    }

}
