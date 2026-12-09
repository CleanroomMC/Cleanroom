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
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.map.objs.Obj2LongMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjSortedMap;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * One piece of shared mutable state, such as the ore dictionary, that takes writes while loading and then freezes.
 * Hooks in the classes holding it call {@link #write} before each write.
 * <p>
 * Once frozen, a write throws {@link PhaseViolation} for a strict mod, and a lenient mod's write goes through and is
 * {@linkplain #report reported}. {@code -Dcleanroom.phases.strict=true} makes every mod strict.
 */
public final class Zone implements Named {

    private static final Obj2LongMap<Note> NOTES = Obj2LongMap.concurrent();

    private static volatile boolean reported;

    private final String name;
    private final String until;

    private volatile boolean open = true;

    /**
     * @param until when it freezes, such as {@code "loading ends"}
     */
    public Zone(String name, String until) {
        this.name = name;
        this.until = until;
    }

    /**
     * Lists what lenient mods wrote after zones froze so far, one line per mod and zone, and logs later ones as they
     * happen.
     */
    public static List<String> report() {
        reported = true;
        Obj2ObjSortedMap<String, List<String>> byMod = Obj2ObjMap.tree();
        NOTES.forEach((note, count) -> byMod.computeIfAbsent(note.mod, _ -> new ArrayList<>())
                .add(note.zone + " (" + count + ")"));
        List<String> lines = new ArrayList<>();
        byMod.forEach((mod, notes) -> lines.add(mod + ": " + String.join(", ", notes.stream().sorted().toList())));
        return lines;
    }

    private static boolean strictEverywhere() {
        return Boolean.getBoolean("cleanroom.phases.strict");
    }

    private static @Nullable Owner sourceOwner(Class<?> type) {
        SourceIndex index = SourceIndex.current();
        if (index == null) {
            return null;
        }
        SourceScan scan = index.source(type);
        if (scan == null || scan.source().origin() == Source.Origin.GAME) {
            return null;
        }
        ModDescriptor mod = index.owner(scan);
        return mod == null ? null : new Owner(mod.id(), scan.cleanroomMod());
    }

    private static @Nullable Owner owner() {
        Optional<Owner> found = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(frames -> frames.map(frame -> sourceOwner(frame.getDeclaringClass()))
                        .filter(owner -> owner != null)
                        .findFirst());
        return found.orElse(null);
    }

    @Override
    public String name() {
        return name;
    }

    public boolean open() {
        return open;
    }

    /**
     * Stops writes. Call it on the game thread.
     */
    public void freeze() {
        open = false;
    }

    /**
     * Before a write.
     *
     * @throws PhaseViolation when the zone froze and the writer is strict
     */
    public void write() {
        if (!open) {
            frozen();
        }
    }

    @Override
    public String toString() {
        return name;
    }

    private void frozen() {
        ModLifecycle.Caller caller = ModLifecycle.caller();
        String mod;
        boolean strict;
        if (caller != null) {
            mod = caller.mod().id();
            strict = caller.strict();
        } else {
            Owner found = owner();
            mod = found == null ? null : found.id();
            strict = found != null && found.strict();
        }
        if (strict || strictEverywhere()) {
            throw new PhaseViolation(mod, name, caller != null ? caller.pass().toString() : "no lifecycle unit",
                    "It took writes until " + until, "wrote");
        }
        Note note = new Note(mod == null ? "unknown" : mod, name);
        long count = NOTES.addAndGet(note, 1);
        if (reported && count == 1) {
            CleanroomLog.mods().warn("Mod {} wrote {} after it froze, which Cleanroom mods may not do", note.mod, name);
        }
    }

    private record Owner(String id, boolean strict) { }

    private record Note(String mod, String zone) { }

}
