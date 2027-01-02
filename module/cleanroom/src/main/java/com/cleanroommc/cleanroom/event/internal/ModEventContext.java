/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.internal;

import com.cleanroommc.cleanroom.common.CleanroomContainer;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;

import org.apache.logging.log4j.ThreadContext;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.LoaderState;
import net.minecraftforge.fml.common.ModContainer;

import java.util.ArrayList;

/**
 * Runs event callbacks as their owning mod, through the lifecycle's per-thread active mod, and tags log lines with it
 * under {@code fml.LogContext}.
 */
public final class ModEventContext {

    public static final boolean LOG_CONTEXT = Boolean.getBoolean("fml.LogContext");

    // The log tag each open enter or mark found, so exit restores it even when no mod was active
    private static final ThreadLocal<ArrayList<String>> TAGS = ThreadLocal.withInitial(ArrayList::new);

    private ModEventContext() { }

    /**
     * The mod credited with a registration made now.
     *
     * @param target what {@code EventBus.register} registers, logged when no mod is active, else null
     */
    public static ModContainer registrationOwner(@Nullable Object target) {
        Loader loader = Loader.instance();
        ModContainer owner = loader.activeModContainer();
        if (owner != null) {
            return owner;
        }
        if (loader.getLoaderState() == LoaderState.NOINIT) {
            return CleanroomContainer.instance();
        }
        if (target != null) {
            FMLLog.log.error(
                    "Unable to determine registrant mod for {}. This is a critical error and should be impossible",
                    target, new Throwable());
        }
        return loader.getMinecraftModContainer();
    }

    /**
     * @return this thread's slot, or null before the Forge lifecycle exists
     */
    public static ForgeLifecycle.@Nullable Slot slot() {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        return lifecycle == null ? null : lifecycle.slot();
    }

    /**
     * Makes {@code owner} this thread's active mod.
     *
     * @param slot this thread's {@link #slot}
     * @return the mod to hand back to {@link #exit}
     */
    @Nullable
    public static ModContainer enter(ForgeLifecycle.@Nullable Slot slot, @Nullable ModContainer owner) {
        // The slot holds only this thread's mod, never the stack fallback that activeMod() adds
        ModContainer previous = mark(slot);
        if (previous != owner || LOG_CONTEXT) {
            set(slot, owner);
        }
        return previous;
    }

    /**
     * Starts a run that switches owners through {@link #set} and ends with {@link #exit}.
     *
     * @return the mod to hand back to {@link #exit}
     */
    @Nullable
    public static ModContainer mark(ForgeLifecycle.@Nullable Slot slot) {
        if (LOG_CONTEXT) {
            TAGS.get().add(ThreadContext.get("mod"));
        }
        return slot == null ? null : slot.mod();
    }

    public static void exit(ForgeLifecycle.@Nullable Slot slot, @Nullable ModContainer previous) {
        if (slot != null && slot.mod() != previous) {
            slot.set(previous);
        }
        if (LOG_CONTEXT) {
            restoreLogMod(TAGS.get().removeLast());
        }
    }

    public static void set(ForgeLifecycle.@Nullable Slot slot, @Nullable ModContainer owner) {
        if (slot != null) {
            slot.set(owner);
        }
        if (LOG_CONTEXT) {
            tag(owner);
        }
    }

    /**
     * Tags this thread's log lines with {@code owner}.
     *
     * @return the tag to hand back to {@link #restoreLogMod}
     */
    @Nullable
    public static String swapLogMod(@Nullable ModContainer owner) {
        String previous = ThreadContext.get("mod");
        tag(owner);
        return previous;
    }

    public static void restoreLogMod(@Nullable String previous) {
        if (previous == null) {
            ThreadContext.remove("mod");
        } else {
            ThreadContext.put("mod", previous);
        }
    }

    private static void tag(@Nullable ModContainer owner) {
        if (owner == null) {
            ThreadContext.remove("mod");
        } else {
            ThreadContext.put("mod", owner.getName());
        }
    }

}
