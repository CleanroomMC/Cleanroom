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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A crash as digesters see it, with the mods its stack traces run through.
 */
public final class Crash {

    private final Throwable failure;
    private final String description;
    private final @Nullable String stage;
    private final boolean booting;
    private final boolean client;
    private final @Nullable SourceIndex index;

    /**
     * @param description what the game was doing, such as "Initializing game"
     * @param stage       what was loading, such as "Loading coremods" or "Pre-initializing mods", or null
     * @param booting     whether boot crashed, before Minecraft started
     */
    public Crash(Throwable failure, String description, @Nullable String stage, boolean booting, boolean client) {
        this.failure = failure;
        this.description = description;
        this.stage = stage;
        this.booting = booting;
        this.client = client;
        index = SourceIndex.current();
    }

    /**
     * Whether the class is the JDK's, by binary name.
     */
    public static boolean jdk(String className) {
        return className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.startsWith("com.sun.");
    }

    static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        ObjSet<Throwable> seen = ObjSet.identity();
        for (Throwable cause = failure; cause != null && seen.add(cause); cause = cause.getCause()) {
            chain.add(cause);
        }
        return chain.reversed();
    }

    public Throwable failure() {
        return failure;
    }

    public String description() {
        return description;
    }

    public @Nullable String stage() {
        return stage;
    }

    public boolean booting() {
        return booting;
    }

    public boolean client() {
        return client;
    }

    /**
     * Every source and the mods they declare, or null when boot crashed before the scan finished.
     */
    public @Nullable SourceIndex index() {
        return index;
    }

    /**
     * The failure and its causes, root cause first.
     */
    public List<Throwable> causes() {
        return causes(failure);
    }

    /**
     * What else was thrown, as the failures of further mods in the same loading step are. Each entry's own causes
     * are {@link #causes(Throwable)}.
     */
    public List<Throwable> suppressed() {
        ObjSet<Throwable> seen = ObjSet.identity();
        List<Throwable> chain = causes();
        chain.forEach(seen::add);
        List<Throwable> found = new ArrayList<>();
        List<Throwable> pending = new ArrayList<>(chain);
        for (int i = 0; i < pending.size(); i++) {
            for (Throwable suppressed : pending.get(i).getSuppressed()) {
                if (seen.add(suppressed)) {
                    found.add(suppressed);
                    pending.addAll(causes(suppressed));
                }
            }
        }
        return found;
    }

    public Throwable root() {
        return causes().getFirst();
    }

    /**
     * The mod a frame runs in.
     *
     * @return null for the JDK, Minecraft, Forge, Cleanroom, a library, and code no source holds
     */
    public @Nullable Suspect suspect(StackTraceElement frame) {
        return owner(frame.getClassName());
    }

    /**
     * A mod by id, as a suspect.
     *
     * @return null for a mod no source declares, a built-in mod and a library
     */
    public @Nullable Suspect suspect(String id) {
        if (index == null || index.mods().builtIn(id)) {
            return null;
        }
        ModDescriptor mod = index.mods().get(id);
        SourceScan scan = index.mods().source(id);
        return mod == null || scan == null || mod.kind() == ModDescriptor.Kind.LIBRARY
                ? null
                : new Suspect(mod, scan.source());
    }

    private @Nullable Suspect suspect(SourceScan scan) {
        for (ModDescriptor mod : index.mods().of(scan.source())) {
            if (mod.kind() != ModDescriptor.Kind.LIBRARY && !index.mods().builtIn(mod.id())) {
                return new Suspect(mod, scan.source());
            }
        }
        return null;
    }

    /**
     * The mod that holds a class, by binary or internal name.
     *
     * @return null for the JDK, Minecraft, Forge, Cleanroom, a library, and a class no source holds
     */
    public @Nullable Suspect owner(String className) {
        SourceScan scan = index == null ? null : index.source(className.replace('.', '/'));
        return scan == null ? null : suspect(scan);
    }

    /**
     * The mod whose source holds a resource, such as a mixin config.
     *
     * @return null when no mod's source holds it
     */
    public @Nullable Suspect holder(String resource) {
        if (index == null) {
            return null;
        }
        for (SourceScan scan : index.sources()) {
            Suspect suspect = scan.has(resource) ? suspect(scan) : null;
            if (suspect != null) {
                return suspect;
            }
        }
        return null;
    }

    /**
     * The mods the stack traces run through, root cause first and {@link #suppressed} last, each once.
     */
    public List<Suspect> suspects() {
        Obj2ObjOrderedMap<String, Suspect> found = Obj2ObjMap.linked();
        List<Throwable> thrown = new ArrayList<>(causes());
        suppressed().forEach(suppressed -> thrown.addAll(causes(suppressed)));
        for (Throwable cause : thrown) {
            for (StackTraceElement frame : cause.getStackTrace()) {
                Suspect suspect = suspect(frame);
                if (suspect != null) {
                    found.putIfAbsent(suspect.mod().id(), suspect);
                }
            }
        }
        return found.valueStream().toList();
    }

    /**
     * The mod whose code threw the root cause, which is the first frame outside the JDK.
     *
     * @return null when that frame isn't a mod's
     */
    public @Nullable Suspect thrower() {
        for (StackTraceElement frame : root().getStackTrace()) {
            if (!jdk(frame.getClassName())) {
                return suspect(frame);
            }
        }
        return null;
    }

    /**
     * A mod, and the source that declares it.
     */
    public record Suspect(ModDescriptor mod, Source source) {

        /**
         * The mod's name and id, such as "Splash Crash Test (splashcrashtest)".
         */
        public String label() {
            return mod.name().equals(mod.id()) ? mod.id() : mod.name() + " (" + mod.id() + ")";
        }

        public String file() {
            return source.path().getFileName().toString();
        }

    }

}
