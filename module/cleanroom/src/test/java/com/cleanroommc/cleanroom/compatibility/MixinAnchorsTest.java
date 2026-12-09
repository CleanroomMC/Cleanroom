/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import org.junit.jupiter.api.Test;

import net.minecraft.world.chunk.storage.AnvilChunkLoader;
import net.minecraftforge.fml.common.FMLModContainer;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModClassLoader;
import net.minecraftforge.fml.common.discovery.ModDiscoverer;
import net.minecraftforge.fml.relauncher.CoreModManager;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Instructions in patched Minecraft methods that mods' mixins change, so they have to stay in those methods.
 */
class MixinAnchorsTest {

    private static List<CodeElement> code(Class<?> owner, String method) throws IOException {
        return ClassFile.of()
                .parse(bytes(owner))
                .methods()
                .stream()
                .filter(each -> each.methodName().equalsString(method))
                .flatMap(each -> each.code().orElseThrow().elementStream())
                .toList();
    }

    private static List<String> calls(Class<?> owner, String method) throws IOException {
        return code(owner, method)
                .stream()
                .filter(InvokeInstruction.class::isInstance)
                .map(InvokeInstruction.class::cast)
                .map(call -> call.owner().asInternalName() + "." + call.name().stringValue())
                .toList();
    }

    @Test
    void theAsyncLoadLooksUpQueuedSavesItself() throws IOException {
        assertThat(code(AnvilChunkLoader.class, "loadChunk__Async"))
                .filteredOn(element -> element instanceof InvokeInstruction call
                        && call.owner().asInternalName().equals("java/util/Map")
                        && call.name().equalsString("get"))
                .hasSize(1);
    }

    @Test
    void loadModsMovesToConstructingBeforeModsConstruct() throws Exception {
        String transition = "net/minecraftforge/fml/common/LoadController.transition";
        String loading = "com/cleanroommc/cleanroom/mod/ModLoading.";
        assertThat(calls(Loader.class, "loadMods"))
                .containsSubsequence(transition, loading + "identifyMods", transition, loading + "constructMods")
                .filteredOn(transition::equals)
                .hasSize(2);
        assertThat(Loader.class.getDeclaredField("mods").getType()).isSameAs(List.class);
        assertThat(Loader.class.getDeclaredField("modClassLoader").getType()).isSameAs(ModClassLoader.class);
        assertThat(Loader.class.getDeclaredField("namedMods").getType()).isSameAs(Map.class);
        assertThat(Loader.class.getDeclaredField("discoverer").getType()).isSameAs(ModDiscoverer.class);
        assertThat(LoadController.class.getDeclaredField("loader").getType()).isSameAs(Loader.class);
    }

    @Test
    void aModsConstructionPostsBeforeItsHandlersAreRead() throws IOException {
        assertThat(calls(LoadController.class,
                "sendEventToModContainer")).contains("com/google/common/eventbus/EventBus.post");
        assertThat(calls(FMLModContainer.class, "constructMod")).containsSubsequence(
                "net/minecraftforge/fml/common/LoadController.sendEventToModContainer",
                "com/google/common/collect/ListMultimap.forEach");
    }

    @Test
    void coremodsReadTheEnvironmentFlag() throws NoSuchFieldException {
        var flag = CoreModManager.class.getDeclaredField("deobfuscatedEnvironment");
        assertThat(flag.getType()).isSameAs(boolean.class);
        assertThat(Modifier.isStatic(flag.getModifiers())).isTrue();
    }

}
