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

import com.cleanroommc.cleanroom.event.EventHooks.ListenerInterceptor;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.IContextSetter;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.fml.common.eventhandler.IGenericEvent;

/**
 * A native listener as one slot of a Forge listener array. Cancellation stays on the event, since old listeners can
 * uncancel.
 */
final class NativeListener implements IEventListener {

    final Entry entry;

    NativeListener(Entry entry) {
        this.entry = entry;
    }

    @Override
    public void invoke(Event event) {
        Entry entry = this.entry;
        boolean canceled = event.isCancelable() && event.isCanceled();
        if (canceled && !entry.receiveCanceled
                || entry.generic != null && entry.generic != ((IGenericEvent<?>) event).getGenericType()) {
            return;
        }
        ForgeLifecycle.Slot slot = ModEventContext.slot();
        ModContainer previous = ModEventContext.enter(slot, entry.owner);
        try {
            if (event instanceof IContextSetter setter) {
                setter.setModContainer(entry.owner);
            }
            ListenerInterceptor[] around = Hooks.interceptors();
            boolean veto = around.length == 0
                    ? NativeCompiler.call(entry, event, canceled)
                    : NativeCompiler.intercept(around, entry, event, canceled);
            // A cancellable Forge class can have subclasses that aren't, like RenderGameOverlayEvent.Post
            if (veto && event.isCancelable()) {
                event.setCanceled(true);
            }
        } finally {
            ModEventContext.exit(slot, previous);
        }
    }

    @Override
    public String toString() {
        return "Native[" + (entry.owner == null ? "" : entry.owner.getModId() + " ") + entry.callback + "]";
    }

}
