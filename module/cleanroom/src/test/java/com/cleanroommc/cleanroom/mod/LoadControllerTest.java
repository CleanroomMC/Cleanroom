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

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;

import com.google.common.collect.ListMultimap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import net.minecraft.launchwrapper.Launch;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.event.FMLEvent;
import net.minecraftforge.fml.common.event.FMLInterModComms.IMCEvent;
import net.minecraftforge.fml.common.event.FMLLoadEvent;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LoadControllerTest {

    @TempDir static Path dir;

    private final List<String> seen = new ArrayList<>();

    private File home;
    private ForgeLifecycle previous;
    private LoadController shown;

    private static ModContainer mod(String id, Object instance, boolean immutable, String... packages) {
        ModMetadata meta = new ModMetadata();
        meta.modId = id;
        return new DummyModContainer(meta) {

            @Override
            public Object getMod() {
                return instance;
            }

            @Override
            public boolean isImmutable() {
                return immutable;
            }

            @Override
            public List<String> getOwnedPackages() {
                return List.of(packages);
            }

        };
    }

    private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static String active(LoadController controller) throws ReflectiveOperationException {
        ModContainer mod = (ModContainer) field(LoadController.class, "activeContainer").get(controller);
        return mod == null ? "nobody" : mod.getModId();
    }

    @SuppressWarnings("unchecked")
    private static ListMultimap<String, ModContainer> owners(LoadController controller)
            throws ReflectiveOperationException {
        return (ListMultimap<String, ModContainer>) field(LoadController.class, "packageOwners").get(controller);
    }

    @BeforeEach
    void keep() throws ReflectiveOperationException {
        home = Launch.minecraftHome;
        Launch.minecraftHome = dir.toFile();
        previous = ForgeLifecycle.current();
        shown = (LoadController) field(Loader.class, "modController").get(Loader.instance());
    }

    @AfterEach
    void restore() throws ReflectiveOperationException {
        Launch.minecraftHome = home;
        field(ForgeLifecycle.class, "current").set(null, previous);
        field(Loader.class, "modController").set(Loader.instance(), shown);
    }

    /**
     * What Forge 1.12.2 sent, in its order. The class loader, table and directory are named by type.
     */
    @Test
    void everyStateIsSentBeforeItsHandlersWithForgesArguments() throws ReflectiveOperationException {
        LoadController controller = new Recorder();
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        CleanroomModContainer mod = ForgeLifecycleTest.container("listener");
        for (Milestone<? extends FMLEvent> pass : List.of(ForgeLifecycle.CONSTRUCT, ForgeLifecycle.PRE_INIT,
                ForgeLifecycle.INIT, ForgeLifecycle.IMC, ForgeLifecycle.POST_INIT, ForgeLifecycle.LOAD_COMPLETE,
                ForgeLifecycle.SERVER_ABOUT_TO_START, ForgeLifecycle.SERVER_STARTING, ForgeLifecycle.SERVER_STARTED,
                ForgeLifecycle.SERVER_STOPPING, ForgeLifecycle.SERVER_STOPPED)) {
            mod.listen(pass, event -> seen.add("  " + event.getClass().getSimpleName()));
        }
        MinecraftServer server = mock(MinecraftServer.class);

        lifecycle.buildModList();
        lifecycle.sorted(List.of(mod));
        lifecycle.run(LaunchPasses.SETUP, ModLoading.classLoader());
        lifecycle.run(Milestone.MODS, null);
        lifecycle.earlyRegistriesFired();
        lifecycle.run(Milestone.OBJECTS, null);
        lifecycle.run(LaunchPasses.MESSAGES, null);
        lifecycle.run(LaunchPasses.LATE_AMEND, null);
        lifecycle.run(Milestone.LOADED, null);
        lifecycle.run(Milestone.SERVER_OPENING, server);
        lifecycle.run(Milestone.WORLD_LOADED, server);
        lifecycle.run(Milestone.SERVER_READY, server);
        lifecycle.run(Milestone.SERVER_CLOSING, server);
        lifecycle.run(Milestone.SERVER_CLOSED, server);

        assertThat(seen).containsExactly("FMLLoadEvent in LOADING",
                "CONSTRUCTING [class loader, table, dependencies] in CONSTRUCTING", "  FMLConstructionEvent",
                "PREINITIALIZATION [table, config] in PREINITIALIZATION", "  FMLPreInitializationEvent",
                "INITIALIZATION [] in INITIALIZATION", "  FMLInitializationEvent", "IMCEvent in POSTINITIALIZATION",
                "  IMCEvent", "POSTINITIALIZATION [] in POSTINITIALIZATION", "  FMLPostInitializationEvent",
                "AVAILABLE [] in AVAILABLE", "  FMLLoadCompleteEvent", "SERVER_ABOUT_TO_START [server] in AVAILABLE",
                "  FMLServerAboutToStartEvent", "SERVER_STARTING [server] in SERVER_ABOUT_TO_START",
                "  FMLServerStartingEvent", "SERVER_STARTED [] in SERVER_STARTING", "  FMLServerStartedEvent",
                "SERVER_STOPPING [] in SERVER_STARTED", "  FMLServerStoppingEvent",
                "SERVER_STOPPED [] in SERVER_STOPPING", "  FMLServerStoppedEvent");
        assertThat(active(controller)).isEqualTo("nobody");
    }

    @Test
    void aStopWithoutAServerStillReachesForgeMods() {
        new Recorder();
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        CleanroomModContainer mod = ForgeLifecycleTest.container("listener");
        mod.listen(ForgeLifecycle.SERVER_STOPPED, _ -> seen.add("stopped"));
        mod.listen(Milestone.SERVER_CLOSED, _ -> seen.add("closed"));
        lifecycle.sorted(List.of(mod));

        try (MockedStatic<FMLCommonHandler> game = mockStatic(FMLCommonHandler.class)) {
            game.when(FMLCommonHandler::instance).thenReturn(mock(FMLCommonHandler.class));

            Loader.instance().serverStopped();
        }

        assertThat(seen).containsExactly("SERVER_STOPPED [] in SERVER_STOPPING", "stopped");
        assertThat(Loader.instance().getLoaderState()).isEqualTo(LoaderState.AVAILABLE);
    }

    /**
     * A cancellation thrown by a mod must propagate unless the window is closing.
     */
    @ParameterizedTest
    @ValueSource(classes = { IllegalArgumentException.class, CancellationException.class })
    void anExceptionFromTheHookLeavesThePassUnwrapped(Class<? extends RuntimeException> type)
            throws ReflectiveOperationException {
        RuntimeException thrown = type.getConstructor(String.class).newInstance("from a mixin");
        new LoadController(Loader.instance()) {

            @Override
            public void distributeStateMessage(LoaderState state, Object... eventData) {
                throw thrown;
            }

        };
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        CleanroomModContainer mod = ForgeLifecycleTest.container("later");
        mod.listen(ForgeLifecycle.INIT, _ -> seen.add("ran"));
        lifecycle.sorted(List.of(mod));

        // Stands in for the real one, whose exitJava would end the test JVM
        FMLCommonHandler handler = mock(FMLCommonHandler.class);
        try (MockedStatic<FMLCommonHandler> game = mockStatic(FMLCommonHandler.class)) {
            game.when(FMLCommonHandler::instance).thenReturn(handler);

            assertThatThrownBy(() -> lifecycle.run(Milestone.OBJECTS, null)).isSameAs(thrown);
            verify(handler, never()).exitJava(anyInt(), anyBoolean());

            when(handler.isDisplayCloseRequested()).thenReturn(true);
            lifecycle.run(Milestone.OBJECTS, null);
            verify(handler).exitJava(0, false);
        }
        assertThat(seen).isEmpty();
    }

    /**
     * FTBLib keeps the multimap it reads, so later modules and mods' own writes must reach the same one.
     */
    @Test
    void packageOwnersAreTheListsForgeKept() throws ReflectiveOperationException {
        assertThat(field(LoadController.class, "packageOwners").getType()).isEqualTo(ListMultimap.class);
        LoadController controller = new LoadController(Loader.instance());
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        ListMultimap<String, ModContainer> kept = owners(controller);
        assertThat(kept.isEmpty()).isTrue();
        ModContainer first = mod("first", new Object(), false, "shared", "first.only");
        ModContainer second = mod("second", new Object(), false, "shared");
        ModContainer injected = mod("injected", new Object(), true, "shared", "injected.only");
        lifecycle.sorted(List.of(first, injected, second));

        controller.buildModObjectList();
        controller.buildModObjectList();

        assertThat(owners(controller)).isSameAs(kept);
        assertThat(kept.get("shared")).containsExactly(first, second);
        assertThat(controller.getPackageOwners("shared")).containsExactly(first, second);
        assertThat(controller.getPackageOwners("first.only")).containsExactly(first);
        assertThat(controller.getPackageOwners("injected.only")).isEmpty();

        kept.put("written", second);
        assertThat(controller.getPackageOwners("written")).containsExactly(second);
        kept.remove("shared", first);
        assertThat(controller.getPackageOwners("shared")).containsExactly(second);
    }

    private final class Recorder extends LoadController {

        Recorder() {
            super(Loader.instance());
        }

        @Override
        public void distributeStateMessage(LoaderState state, Object... eventData) {
            String arguments = Arrays.stream(eventData)
                    .map(each -> each == ModLoading.classLoader()
                            ? "class loader"
                            : each == ModLoading.table()
                                    ? "table"
                                    : each == ModLoading.reverseDependencies()
                                            ? "dependencies"
                                            : each.equals(CleanroomEnvironment.configDirectory().toFile())
                                                    ? "config"
                                                    : each instanceof MinecraftServer ? "server" : each.toString())
                    .collect(Collectors.joining(", ", "[", "]"));
            seen.add(state.name() + " " + arguments + state());
        }

        @Override
        public void distributeStateMessage(Class<?> customEvent) {
            assertThat(customEvent).isIn(FMLLoadEvent.class, IMCEvent.class);
            seen.add(customEvent.getSimpleName() + state());
        }

        private String state() {
            List<LoaderState> in = Arrays.stream(LoaderState.values()).filter(this::isInState).toList();
            assertThat(in).hasSize(1);
            assertThat(ForgeLifecycle.current().dispatching()).isNull();
            return " in " + in.getFirst().name();
        }

    }

}
