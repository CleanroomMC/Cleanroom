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

import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.mod.Mods;

import com.google.gson.JsonElement;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.eventhandler.Event;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * BNBGamingCore hooks {@code AdvancementManager.loadBuiltInAdvancements}, which Strata's advancements replace.
 */
public final class BNBGamingCoreModule {

    private static final String EVENT = "com.bloodnbonesgaming.bnbgamingcore.events.AdvancementAboutToLoadEvent";
    private static final @Nullable MethodHandle CREATE;
    private static final @Nullable MethodHandle JSON;

    static {
        MethodHandle create = null;
        MethodHandle json = null;
        if (Mods.isLoaded("bnbgamingcore")) {
            try {
                Class<?> event = Class.forName(EVENT, false, BNBGamingCoreModule.class.getClassLoader());
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                create = lookup.findConstructor(event, MethodType.methodType(void.class, ResourceLocation.class,
                                JsonElement.class));
                json = lookup.findVirtual(event, "getJson", MethodType.methodType(JsonElement.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("BNBGamingCore has no " + EVENT, e);
            }
        }
        CREATE = create;
        JSON = json;
    }

    private BNBGamingCoreModule() { }

    /**
     * BNBGamingCore's {@code AdvancementAboutToLoadEvent}, posted for each advancement vanilla loads from its jar and
     * nothing overrides. Listeners get a copy, because {@code json} outlives this load and they may edit in place.
     *
     * @return the advancement's json after listeners replace it, or null when one cancels it
     */
    public static @Nullable JsonElement aboutToLoad(ResourceLocation id, JsonElement json) {
        if (CREATE == null || !"minecraft".equals(id.getNamespace())) {
            return json;
        }
        try {
            Event event = (Event) CREATE.invoke(id, json.deepCopy());
            return Events.post(event).isCanceled() ? null : (JsonElement) JSON.invoke(event);
        } catch (Throwable e) {
            throw new IllegalStateException("BNBGamingCore's advancement event failed for " + id, e);
        }
    }

}
