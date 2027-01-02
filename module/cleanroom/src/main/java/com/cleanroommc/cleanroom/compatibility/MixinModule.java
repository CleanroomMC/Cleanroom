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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.edit.IMixinEditor;
import org.spongepowered.asm.mixin.edit.MixinEdits;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Edits mods' mixins whose targets Cleanroom changed.
 */
public final class MixinModule {

    // Mixin classes keep the names in their jar, so a dev environment can see either
    private static final Set<String> CRASH_TEXT_METHODS = Set.of("getCompleteReport", "func_71502_e",
            "getSectionsInStringBuilder", "func_71506_a");
    // LoliASM, and the package its forks NormalASM, FermiumASM and BlahajASM share
    private static final List<String> LOLIASM = List.of("zone.rong.loliasm", "mirror.normalasm");
    private static final String FINISH_LOADING = "finishLoading(Lnet/minecraft/client/renderer/texture/Stitcher;"
            + "Lnet/minecraftforge/fml/common/ProgressManager$ProgressBar;II)V";
    private static final String UPLOAD = "upload(Lnet/minecraft/client/renderer/texture/Stitcher;"
            + "Lnet/minecraftforge/fml/common/ProgressManager$ProgressBar;)V";

    private MixinModule() { }

    public static void register() {
        // Cleanroom has no recipe book, so there is nothing to hide
        for (String mixin : List.of("UTRecipeBookInvMixin", "UTRecipeBookCraftMixin", "UTRecipeBookGUIMixin")) {
            MixinEdits.of("mod.acgaming.universaltweaks.tweaks.misc.recipebook.mixin." + mixin).cancel();
        }
        // ModPatches.controllable stops the mod casting to these
        for (String mixin : List.of("RecipeBookGuiMixin", "RecipeBookPageAccessor", "RecipeBookPageMixin")) {
            MixinEdits.of("com.mrcrayfish.controllable.mixin.client." + mixin).cancel();
        }
        // It replaces SoundHandler's reload, which reads sounds.json from Strata
        MixinEdits.of("mod.acgaming.universaltweaks.tweaks.performance.audioreload.mixin.UTAudioReloadMixin").cancel();
        // Cleanroom indexes crafting lookups, which these replace with their own cache or index
        MixinEdits.of("mod.acgaming.universaltweaks.tweaks.performance.craftingcache.mixin.UTCraftingManagerMixin")
                .cancel();
        MixinEdits.of("com.sosea1.fastsuite112.mixin.CraftingManagerMixin").cancel();
        // Cleanroom indexes smelting lookups in FurnaceTable, which these replace with maps it doesn't use
        for (String loliasm : LOLIASM) {
            MixinEdits.of(loliasm + ".common.recipes.mixins.FurnaceRecipesMixin").cancel();
        }
        // Cleanroom uploads the stitched atlas in TextureMap.upload, which finishLoading hands to the client thread
        MixinEdits.of("com.supermartijn642.fusion.mixin.TextureAtlasMixin").edit(MixinModule::fusionUpload);
        // Cleanroom's ChatTabCompleter has no complete() of its own to inject into
        MixinEdits.of("org.embeddedt.vintagefix.mixin.bugfix.tab_complete_ddos.ChatTabCompleterMixin").cancel();
        // The splash shows a crash during Minecraft's load, before LoliASM's init error screen loads resources for it
        for (String loliasm : LOLIASM) {
            MixinEdits.of(loliasm + ".common.crashes.mixins.MinecraftMixin").edit(MixinModule::splashCrash);
        }
        // Cleanroom writes the report's text, and LoliASM's crash screen still reads the suspects this mixin collects
        for (String loliasm : LOLIASM) {
            MixinEdits.of(loliasm + ".common.crashes.mixins.CrashReportMixin")
                    .edit(mixin -> mixin.methods.removeIf(method -> CRASH_TEXT_METHODS.contains(method.name)));
        }
        // It frees Custom Loading Screen's textures once the splash is over, which Minecraft tells SplashContext
        MixinEdits.of("github.kasuminova.stellarcore.mixin.minecraft.forge.MixinSplashProgress")
                .edit(MixinModule::splashContext);
        MixinEdits.register(new LostHooks());
        // They reuse event instances and reset Forge's Event fields by reflection, which Cleanroom's Event doesn't keep
        for (String mixin : List.of("org.embeddedt.vintagefix.mixin.allocation_rate.MixinBiome",
                "org.embeddedt.vintagefix.mixin.allocation_rate.AccessorBiomeColorEvent")) {
            MixinEdits.of(mixin).cancel();
        }
        for (String loliasm : LOLIASM) {
            for (String mixin : List.of("FMLCommonHandlerMixin", "ForgeEventFactoryMixin",
                    "blocks.NeighborNotifyEventMixin", "capabilities.AttachCapabilitiesEventMixin",
                    "gameevent.PlayerTickEventMixin", "gameevent.RenderTickEventMixin", "gameevent.TickEventMixin",
                    "gameevent.WorldTickEventMixin")) {
                MixinEdits.of(loliasm + ".common.singletonevents.mixins." + mixin).cancel();
            }
        }
    }

    /**
     * Calls {@code SplashContext.crash} once LoliASM has saved the report, which exits when the splash showed it.
     */
    private static void splashCrash(ClassNode mixin) {
        for (MethodNode method : mixin.methods) {
            if (!method.name.equals("displayInitErrorScreen")) {
                continue;
            }
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.name.equals("outputReport")) {
                    InsnList show = new InsnList();
                    show.add(new VarInsnNode(Opcodes.ALOAD, 1));
                    show.add(new MethodInsnNode(Opcodes.INVOKESTATIC,
                            "com/cleanroommc/cleanroom/client/sdl/SplashContext", "crash",
                            "(Lnet/minecraft/crash/CrashReport;)V", false));
                    method.instructions.insert(call, show);
                    return;
                }
            }
        }
    }

    /**
     * Points a mixin of {@code SplashProgress} at {@code SplashContext}.
     */
    private static void splashContext(ClassNode mixin) {
        for (AnnotationNode annotation : mixin.invisibleAnnotations) {
            if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")) {
                int value = annotation.values.indexOf("value");
                annotation.values.set(value + 1,
                        List.of(Type.getObjectType("com/cleanroommc/cleanroom/client/sdl/SplashContext")));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void fusionUpload(ClassNode mixin) {
        for (MethodNode method : mixin.methods) {
            if (method.visibleAnnotations == null) {
                continue;
            }
            for (AnnotationNode annotation : method.visibleAnnotations) {
                for (int i = 0; annotation.values != null && i < annotation.values.size(); i += 2) {
                    if (annotation.values.get(i).equals("method")) {
                        ((List<String>) annotation.values.get(i + 1)).replaceAll(target -> target.equals(FINISH_LOADING)
                                ? UPLOAD
                                : target);
                    }
                }
            }
        }
    }

    /**
     * Cancels mixins whose targets Cleanroom replaced or moved out of reach, and warns once for each mod that loses
     * hooks this way.
     */
    static final class LostHooks implements IMixinEditor {

        // Forge's splash thread, its textures and its crash callable are gone
        // and Minecraft no longer calls SplashProgress
        private static final String SPLASH = "Cleanroom's splash replaces Forge's";
        // LWJGL loads on the boot loader, which mixins never reach
        private static final String LWJGL = "LWJGL loads before mixins can apply";
        private static final Map<String, Lost> MIXINS = new HashMap<>();

        static {
            lost("StellarCore", "its splash upload buffer tweak", SPLASH,
                    "github.kasuminova.stellarcore.mixin.forge.memory.MixinSplashUploadBufferLifecycle");
            lost("Startup Timer", "its load timer", SPLASH, "org.embeddedt.startuptimer.mixin.SplashProgressMixin");
            lost("Legacy4J", "its loading screen", SPLASH, "wily.legacy.mixin.client.SplashProgressMixin");
            lost("TerrariaCraft", "its loading screen", SPLASH,
                    "org.zeith.terraria.asm.mixins.client.SplashProgressMixin");
            lost("Ender's Modpack Tweaks", "its loading screen", SPLASH,
                    "io.enderdev.endermodpacktweaks.mixin.minecraftforge.SplashProgressMixin");
            lost("FPSMaster", "its loading screen", SPLASH, "top.fpsmaster.forge.mixin.MixinSplashScreen");
            lost("ApricityUI", "its loading screen", SPLASH, "com.sighs.apricityui.mixin.client.SplashRenderMixin");
            lost("Actinium", "its loading screen and crash details", SPLASH,
                    "com.dhj.actinium.mixin.vintage.core.startup.MixinSplashProgress",
                    "com.dhj.actinium.mixin.vintage.core.crash.MixinSplashProgressCallable");
            lost("Celeritas", "its crash details", SPLASH,
                    "org.taumc.celeritas.mixin.core.crash.SplashProgressCallableMixin");
            lost("Demonica", "its loading screen", SPLASH, "com.demonica.mixin.core.startup.MixinSplashProgress");
            lost("Resource Data Pack Loader", "its loading screen logo", SPLASH,
                    "mctmods.resourcedatapackloader.mixin.integration.forge.ISplashTexture",
                    "mctmods.resourcedatapackloader.mixin.integration.forge.MixinSplashProgressLogo");
            lost("Tiag Things", "its loading screen", SPLASH, "BananaFructa.TiagThings.mixin.SplashScreen");
            lost("World Launcher", "its loading screen", SPLASH, "neiron.worldlauncher.mixins.MixinSplashProgress");
            lost("Celeritas Extra", "its adaptive sync option", LWJGL,
                    "com.sumirelabs.celeritasextra.mixin.adaptive_sync.MixinDisplay");
            lost("Keyyyyyyyy", "its keyboard fix", LWJGL, "at.yedel.keyyyyyyyy.mixin.KeyboardMixin");
            lost("CrankShaft", "its GL state tracking", LWJGL, "dev.engine_room.flywheel.backend.mixin.MixinGL15",
                    "dev.engine_room.flywheel.backend.mixin.MixinGL20",
                    "dev.engine_room.flywheel.backend.mixin.MixinGL30");
        }

        private final ObjSet<String> warned = ObjSet.concurrent();

        private static void lost(String mod, String hook, String reason, String... mixins) {
            Lost lost = new Lost(mod, hook, reason);
            for (String mixin : mixins) {
                MIXINS.put(mixin, lost);
            }
        }

        @Override
        public boolean shouldLoad(String mixinClassName) {
            Lost lost = MIXINS.get(mixinClassName);
            if (lost == null) {
                return true;
            }
            if (warned.add(lost.mod)) {
                CleanroomLog.compatibility().warn("{} loses {}, since {}", lost.mod, lost.hook, lost.reason);
            }
            return false;
        }

        @Override
        public String toString() {
            return "Cleanroom";
        }

        private record Lost(String mod, String hook, String reason) { }

    }

}
