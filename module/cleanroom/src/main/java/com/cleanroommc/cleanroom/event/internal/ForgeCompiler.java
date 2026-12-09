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

import com.cleanroommc.cleanroom.event.Event.Priority;

import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IEventListener;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the {@link IEventListener} array a Forge route dispatches on one lane. Each non-empty bucket starts with its
 * {@link EventPriority} marker. Monitors follow the {@code LOWEST} bucket with no marker, so the phase stays there.
 */
public final class ForgeCompiler {

    /**
     * The array of a lane whose every post events.json disabled. Posts on it return false.
     */
    public static final IEventListener[] DISABLED = new IEventListener[0];

    private static final IEventListener[] EMPTY = new IEventListener[0];
    private static final EventPriority[] BUCKETS = EventPriority.values();
    private static final byte[] PRIORITIES = {
            Priority.HIGHEST, Priority.HIGH, Priority.NORMAL, Priority.LOW, Priority.LOWEST
    };

    private ForgeCompiler() { }

    public static byte priority(EventPriority bucket) {
        return PRIORITIES[bucket.ordinal()];
    }

    /**
     * A native listener's own priority, or {@code bucket} for a legacy one.
     */
    public static byte priority(IEventListener listener, byte bucket) {
        return listener instanceof NativeListener view ? view.entry.priority : bucket;
    }

    /**
     * The nearest bucket. The standard constants keep their relative order.
     */
    public static EventPriority bucket(byte priority) {
        if (priority >= 96) {
            return EventPriority.HIGHEST;
        }
        if (priority >= 32) {
            return EventPriority.HIGH;
        }
        if (priority >= -32) {
            return EventPriority.NORMAL;
        }
        return priority >= -96 ? EventPriority.LOW : EventPriority.LOWEST;
    }

    static IEventListener[] compile(List<Entry> sorted, int lane) {
        var out = new ArrayList<IEventListener>(sorted.size() + BUCKETS.length);
        EventPriority current = null;
        for (Entry entry : sorted) {
            if (entry.lane != Entry.ALL_LANES && entry.lane != lane) {
                continue;
            }
            if (entry.priority != Priority.MONITOR) {
                EventPriority bucket = bucket(entry.priority);
                if (bucket != current) {
                    out.add(bucket);
                    current = bucket;
                }
            }
            out.add(entry.forgeView);
        }
        return out.isEmpty() ? EMPTY : out.toArray(EMPTY);
    }

}
