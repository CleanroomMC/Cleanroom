/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.crash;

import com.cleanroommc.cleanmix.CleanMixHooks;
import com.cleanroommc.cleanroom.boot.crash.Crash;
import com.cleanroommc.cleanroom.boot.crash.CrashText;
import com.cleanroommc.cleanroom.boot.crash.Crashes;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import net.minecraft.crash.CrashReport;
import net.minecraft.crash.CrashReportCategory;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.LoaderState.ModState;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;
import net.minecraftforge.fml.relauncher.FMLLaunchHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes Minecraft's crash reports with {@link CrashText}, as boot writes its own.
 */
public final class CrashReportHooks {

    // Details the report writes itself, or that only add noise
    private static final Set<String> DROPPED = Set.of("Minecraft Version", "Operating System", "Java Version",
            "Java VM Version", "Memory", "JVM Flags", "IntCache", "FML", "Cleanroom Version",
            "Loaded coremods (and transformers)", "Launched Version", "GL Caps", "Using VBOs", "Is Modded", "Type");
    private static final Set<String> SYSTEM = Set.of("CPU", "OpenGL", "LWJGL", "Resource Packs", "Current Language",
            "Profiler Position", "Player Count");

    private CrashReportHooks() { }

    /**
     * The report's text. Minecraft's system details become the system section, and the details mods add become notes.
     */
    public static String write(CrashReport report, List<CrashReportCategory> sections) {
        Crash crash = crash(report);
        var cleanroom = Mods.get("cleanroom");
        String version = cleanroom != null ? cleanroom.version() : System.getProperty("cleanroom.version", "unknown");
        CrashText text = new CrashText(crash, Crashes.digest(crash),
                version).methods(FMLDeobfuscatingRemapper.INSTANCE::mapMemberName);
        for (CrashReportCategory section : sections) {
            text.detail(section.getName(), entries(section));
        }
        String mixins = CleanMixHooks.mixinsInStackTrace(report.getCrashCause());
        if (mixins != null) {
            text.note("Mixins in the stack trace", mixins);
        }
        String transformed = Crashes.transformedInStackTrace(report.getCrashCause());
        if (transformed != null) {
            text.note("Transformed classes in the stack trace", transformed);
        }
        entries(report.getCategory()).forEach((label, value) -> {
            if (SYSTEM.contains(label)) {
                text.system(label, value);
            } else if (!DROPPED.contains(label)) {
                text.note(label, value);
            }
        });
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        List<CrashText.Mod> mods = new ArrayList<>();
        for (ModContainer mod : ModLoading.mods()) {
            ModState state = lifecycle == null ? ModState.AVAILABLE : lifecycle.state(mod);
            mods.add(new CrashText.Mod(mod.getModId(), mod.getVersion(),
                    mod.getSource() == null ? "" : mod.getSource().getName(),
                    state == ModState.ERRORED ? "errored" : null));
        }
        text.mods(mods, lifecycle == null ? mods.size() : lifecycle.active().size());
        return text.write();
    }

    /**
     * The problems a digester reframes the crash as, or none.
     */
    public static List<String> problems(CrashReport report) {
        return Crashes.digest(crash(report)).problems();
    }

    private static Crash crash(CrashReport report) {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        LoaderState state = lifecycle == null ? null : lifecycle.state();
        boolean loading = state != null
                && state.ordinal() >= LoaderState.CONSTRUCTING.ordinal()
                && state.ordinal() < LoaderState.AVAILABLE.ordinal();
        var side = FMLLaunchHandler.side();
        return new Crash(report.getCrashCause(), report.getDescription(), loading ? state.getPrettyName() : null, false,
                side != null && side.isClient());
    }

    private static Map<String, String> entries(CrashReportCategory category) {
        Obj2ObjOrderedMap<String, String> entries = Obj2ObjMap.linked();
        for (CrashReportCategory.Entry entry : category.getEntries()) {
            entries.put(entry.getKey(), entry.getValue());
        }
        return entries.asMap();
    }

}
