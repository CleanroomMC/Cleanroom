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

import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.MarshalRegistry;
import com.cleanroommc.cleanroom.marshal.Marshals;

/**
 * Posted once after all mods finish setup, before pre-initialization. Subscribe during setup.
 * Register on the posting thread before the event returns. Built-in marshals are already available.
 * <pre>{@code
 * Events.on(MarshalRegistryEvent.class).listen(event -> {
 *     event.register(Id.class, (out, id) -> out.varSignedInt(id.value()), in -> new Id(in.varSignedInt()));
 *     Marshals.TEXT.xmap(Name::new, Name::value).registerAs(event, Name.class);
 * });
 * }</pre>
 */
public record MarshalRegistryEvent() implements Event, MarshalRegistry {

    private static final ThreadLocal<MarshalRegistryEvent> ACTIVE = new ThreadLocal<>();

    static void post() {
        var event = new MarshalRegistryEvent();
        ACTIVE.set(event);
        try {
            Events.post(event);
        } finally {
            ACTIVE.remove();
        }
    }

    @Override
    public <T> Marshal<T> register(Class<T> type, Marshal<T> marshal) {
        if (ACTIVE.get() != this) {
            throw new IllegalStateException("Marshals can only be registered during MarshalRegistryEvent");
        }
        return Marshals.REGISTRY.register(type, marshal);
    }

}
