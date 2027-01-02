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

import com.cleanroommc.cleanroom.boot.crash.Crash.Suspect;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.common.base.Strings;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * A crash report with a summary.
 */
public final class CrashText {

    public static final String HEADER = "---- Minecraft Crash Report ----";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String INDENT = "    ";
    private static final String[][] PLUMBING = {
            { "jdk.internal.reflect.", "reflection" }, { "java.lang.reflect.", "reflection" },
            { "java.lang.invoke.", "reflection" }, { "sun.reflect.", "reflection" }, { "jdk.internal.vm.", "the JDK" },
            { "java.lang.ScopedValue", "the JDK" }, { "java.lang.Thread.run", "the JDK" },
            { "com.google.common.eventbus.", "an event bus" },
            { "com.google.common.util.concurrent.DirectExecutor.", "an event bus" },
            { "net.minecraftforge.fml.common.eventhandler.ASMEventHandler", "an event bus" },
            { "com.cleanroommc.cleanroom.mod.lifecycle.ModLifecycle", "the mod lifecycle" },
            { "com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle", "the mod lifecycle" },
            { "java.lang.ClassLoader.", "class loading" }, { "java.security.SecureClassLoader.", "class loading" },
            { "java.lang.Class.forName", "class loading" },
            { "com.cleanroommc.cleanroom.boot.GameLoader", "class loading" },
            { "com.cleanroommc.cleanroom.boot.SharedLoader", "class loading" },
            { "com.cleanroommc.cleanroom.boot.Transforms.", "class loading" },
            { "net.minecraft.launchwrapper.LaunchClassLoader.", "class loading" },
            { "com.cleanroommc.cleanroom.boot.Main.", "the launcher" },
            { "com.cleanroommc.cleanroom.boot.Boot.", "the launcher" },
            { "com.cleanroommc.cleanroom.boot.splash.Splash.", "the launcher" },
            { "net.minecraft.launchwrapper.Launch.", "the launcher" }, { "org.prismlauncher.", "the launcher" },
            { "org.multimc.", "the launcher" }
    };

    private final Crash crash;
    private final CrashDigest digest;
    private final String version;
    private final Obj2ObjOrderedMap<String, Map<String, String>> details = Obj2ObjMap.linked();
    private final Obj2ObjOrderedMap<String, String> notes = Obj2ObjMap.linked();
    private final Obj2ObjOrderedMap<String, String> system = Obj2ObjMap.linked();

    private UnaryOperator<String> methods = UnaryOperator.identity();
    private List<Mod> mods = List.of();
    private int active;

    /**
     * @param version Cleanroom's version
     */
    public CrashText(Crash crash, CrashDigest digest, String version) {
        this.crash = crash;
        this.digest = digest;
        this.version = version;
    }

    private static String describe(Throwable failure) {
        String name = failure.getClass().getSimpleName();
        return failure.getMessage() == null ? name : name + ": " + failure.getMessage().replace("\n", "\n" + INDENT);
    }

    private static @Nullable String plumbing(String method) {
        for (String[] each : PLUMBING) {
            if (method.startsWith(each[0])) {
                return each[1];
            }
        }
        return null;
    }

    private static void section(StringBuilder out, String title) {
        out.append("\n== ").append(title).append(" ==\n");
    }

    private static void entry(StringBuilder out, String label, String value) {
        String shown = value.strip().replace("\r", "").replace("\t", INDENT);
        if (shown.isEmpty()) {
            return;
        }
        out.append(label).append(':');
        if (shown.indexOf('\n') >= 0) {
            out.append('\n').append(INDENT).append(shown.replace("\n", "\n" + INDENT));
        } else {
            out.append(' ').append(shown);
        }
        out.append('\n');
    }

    /**
     * Names methods in stack traces, such as srg names by their mcp names.
     */
    public CrashText methods(UnaryOperator<String> methods) {
        this.methods = methods;
        return this;
    }

    /**
     * What the game knew where it crashed, such as the block being rendered.
     */
    public CrashText detail(String title, Map<String, String> entries) {
        if (!entries.isEmpty()) {
            details.put(title, entries);
        }
        return this;
    }

    /**
     * Something a mod adds to every crash report.
     */
    public CrashText note(String label, String value) {
        notes.put(label, value);
        return this;
    }

    /**
     * A line about the machine and the game's setup. A label Cleanroom writes itself, such as CPU, takes this value.
     */
    public CrashText system(String label, String value) {
        system.put(label, value);
        return this;
    }

    private Obj2ObjOrderedMap<String, String> system() {
        Runtime runtime = Runtime.getRuntime();
        long mb = 1024 * 1024;
        Obj2ObjOrderedMap<String, String> all = Obj2ObjMap.linked();
        all.put("Java",
                Runtime.version() + ", " + System.getProperty("java.vm.name") + " (" + System.getProperty("java.vendor")
                        + ")");
        all.put("OS",
                System.getProperty("os.name") + " " + System.getProperty("os.version") + " ("
                        + System.getProperty("os.arch") + ")");
        all.put("CPU", runtime.availableProcessors() + " threads");
        all.put("Memory",
                (runtime.totalMemory() - runtime.freeMemory()) / mb + " MB used of " + runtime.totalMemory() / mb
                        + " MB, up to " + runtime.maxMemory() / mb + " MB");
        all.put("JVM flags",
                ManagementFactory.getRuntimeMXBean()
                        .getInputArguments()
                        .stream()
                        .filter(argument -> argument.startsWith("-X"))
                        .collect(Collectors.joining(" ")));
        all.putAll(system);
        return all;
    }

    /**
     * @param active how many of the mods load, as the rest are disabled or left out
     */
    public CrashText mods(List<Mod> mods, int active) {
        this.mods = List.copyOf(mods);
        this.active = active;
        return this;
    }

    public String write() {
        StringBuilder out = new StringBuilder();
        out.append(HEADER).append('\n');
        out.append("Time: ").append(LocalDateTime.now().format(TIME)).append('\n');
        out.append("Description: ").append(crash.description()).append('\n');
        out.append("Version: Cleanroom ").append(version).append('\n');

        section(out, "Reason");
        if (digest.headline() != null) {
            out.append(digest.headline()).append('\n');
            out.append("The error: ").append(describe(crash.root())).append('\n');
        } else {
            out.append(describe(crash.root())).append('\n');
            Suspect thrower = crash.thrower();
            if (thrower != null || crash.stage() != null) {
                out.append("Thrown")
                        .append(thrower == null ? "" : " in " + thrower.label())
                        .append(crash.stage() == null ? "" : " while " + StringUtils.uncapitalize(crash.stage()))
                        .append('\n');
            }
        }
        for (String problem : digest.problems()) {
            out.append("- ").append(problem).append('\n');
        }

        List<Suspect> suspects = suspects();
        if (!suspects.isEmpty()) {
            section(out, "Suspects");
            for (Suspect suspect : suspects) {
                out.append("- ")
                        .append(suspect.label())
                        .append(' ')
                        .append(suspect.mod().version())
                        .append(", ")
                        .append(suspect.file())
                        .append('\n');
            }
        }

        List<String> advice = new ArrayList<>(digest.advice());
        if (advice.isEmpty() && digest.problems().isEmpty() && !suspects.isEmpty()) {
            advice.add("Update " + suspects.getFirst().label()
                            + ", or remove it. If that doesn't help, send this report to " + "its authors");
        }
        if (!advice.isEmpty()) {
            section(out, "Advice");
            advice.forEach(line -> out.append("- ").append(line).append('\n'));
        }

        section(out, "Stack trace");
        trace(out);

        if (!details.isEmpty()) {
            section(out, "Details");
            details.forEach((title, entries) -> {
                out.append("-- ").append(title).append(" --\n");
                entries.forEach((label, value) -> entry(out, label, value));
            });
        }

        if (!notes.isEmpty()) {
            section(out, "Mod notes");
            notes.forEach((label, value) -> entry(out, label, value));
        }

        section(out, "System");
        system().forEach((label, value) -> entry(out, label, value));

        if (!mods.isEmpty()) {
            section(out, "Mods (" + mods.size() + ", " + active + " active)");
            int id = mods.stream().mapToInt(mod -> mod.id().length()).max().orElse(0);
            int version = mods.stream().mapToInt(mod -> mod.version().length()).max().orElse(0);
            for (Mod mod : mods) {
                out.append(Strings.padEnd(mod.id(), id, ' '))
                        .append("  ")
                        .append(Strings.padEnd(mod.version(), version, ' '))
                        .append("  ")
                        .append(mod.file());
                if (mod.state() != null) {
                    out.append("  (").append(mod.state()).append(')');
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    /**
     * Blamed mods first, then the mods the stack traces run through.
     */
    private List<Suspect> suspects() {
        Obj2ObjOrderedMap<String, Suspect> all = Obj2ObjMap.linked();
        for (String id : digest.blame()) {
            Suspect suspect = crash.suspect(id);
            if (suspect != null) {
                all.put(id, suspect);
            }
        }
        crash.suspects().forEach(suspect -> all.putIfAbsent(suspect.mod().id(), suspect));
        return all.valueStream().toList();
    }

    private void trace(StringBuilder out) {
        trace(out, crash.causes());
        for (Throwable suppressed : crash.suppressed()) {
            out.append("also thrown ");
            trace(out, Crash.causes(suppressed));
        }
    }

    /**
     * Root cause first, then each exception that wraps it, with only the frames the one before didn't show.
     */
    private void trace(StringBuilder out, List<Throwable> causes) {
        StackTraceElement[] shown = new StackTraceElement[0];
        for (int i = 0; i < causes.size(); i++) {
            Throwable cause = causes.get(i);
            if (i > 0) {
                out.append("wrapped in ");
            }
            out.append(cause.getClass().getName());
            if (cause.getMessage() != null) {
                out.append(": ").append(cause.getMessage().replace("\n", "\n" + INDENT));
            }
            out.append('\n');
            StackTraceElement[] frames = cause.getStackTrace();
            int shared = 0;
            while (shared < frames.length
                    && shared < shown.length
                    && frames[frames.length - 1 - shared].equals(shown[shown.length - 1 - shared])) {
                shared++;
            }
            frames(out, frames, frames.length - shared);
            shown = frames;
        }
    }

    private void frames(StringBuilder out, StackTraceElement[] frames, int count) {
        Set<String> folded = new LinkedHashSet<>();
        int run = 0;
        for (int i = 0; i < count; i++) {
            String plumbing = i == 0 ? null : plumbing(frames[i].getClassName() + "." + frames[i].getMethodName());
            if (plumbing != null) {
                folded.add(plumbing);
                run++;
                continue;
            }
            fold(out, folded, run);
            run = 0;
            frame(out, frames[i]);
        }
        fold(out, folded, run);
    }

    private void fold(StringBuilder out, Set<String> folded, int run) {
        if (run == 0) {
            return;
        }
        List<String> list = List.copyOf(folded);
        String owners = list.size() == 1
                ? list.getFirst()
                : String.join(", ", list.subList(0, list.size() - 1)) + " and " + list.getLast();
        out.append(INDENT)
                .append("... ")
                .append(run)
                .append(run == 1 ? " frame in " : " frames in ")
                .append(owners)
                .append('\n');
        folded.clear();
    }

    private void frame(StringBuilder out, StackTraceElement frame) {
        out.append(INDENT)
                .append("at ")
                .append(frame.getClassName())
                .append('.')
                .append(methods.apply(frame.getMethodName()))
                .append('(');
        if (frame.isNativeMethod()) {
            out.append("Native Method");
        } else if (frame.getFileName() == null) {
            out.append("Unknown Source");
        } else {
            out.append(frame.getFileName());
            if (frame.getLineNumber() >= 0) {
                out.append(':').append(frame.getLineNumber());
            }
        }
        out.append(')');
        Suspect suspect = crash.suspect(frame);
        if (suspect != null) {
            out.append(" [").append(suspect.mod().id()).append(']');
        }
        out.append('\n');
    }

    /**
     * A line in the mod list.
     *
     * @param state what went unusually for the mod, such as "errored", or null
     */
    public record Mod(String id, String version, String file, @Nullable String state) implements Keyed { }

}
