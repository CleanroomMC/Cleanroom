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

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.mod.lifecycle.Pass;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.common.primitives.Primitives;
import org.jspecify.annotations.Nullable;

import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.event.FMLEvent;

/**
 * A point in loading that mods listen for through {@link ModSetup#lifecycle}. At a milestone of the launch, each mod's
 * listeners run at its turn in load order. A milestone a mod declares runs every listener on the thread that reaches
 * it.
 */
public final class Milestone<T> extends Pass<T> {

    /**
     * All mod entrypoints have returned from setup.
     */
    public static final Milestone<Void> MODS = new Milestone<>("mods", Void.class);
    /**
     * Game object registries and object holders are ready. Strata data reloads separately.
     */
    public static final Milestone<Void> OBJECTS = new Milestone<>("objects", Void.class);
    /**
     * The game has reached load completion.
     */
    public static final Milestone<Void> LOADED = new Milestone<>("loaded", Void.class);
    /**
     * This server is about to load its worlds.
     */
    public static final Milestone<MinecraftServer> SERVER_OPENING = new Milestone<>("server_opening",
            MinecraftServer.class);
    /**
     * This server has loaded its worlds.
     */
    public static final Milestone<MinecraftServer> WORLD_LOADED = new Milestone<>("world_loaded",
            MinecraftServer.class);
    /**
     * This server has started.
     */
    public static final Milestone<MinecraftServer> SERVER_READY = new Milestone<>("server_ready",
            MinecraftServer.class);
    /**
     * This server has begun shutting down.
     */
    public static final Milestone<MinecraftServer> SERVER_CLOSING = new Milestone<>("server_closing",
            MinecraftServer.class);
    /**
     * This server has stopped.
     */
    public static final Milestone<MinecraftServer> SERVER_CLOSED = new Milestone<>("server_closed",
            MinecraftServer.class);

    private Milestone(Object key, Class<T> payloadType) {
        super(key, payloadType);
    }

    /**
     * Reached in each mod's turn of the pass that sends Forge's event, with the event built for that mod.
     */
    public static <T extends FMLEvent> Milestone<T> legacy(Class<T> event) {
        return new Milestone<>(event, event);
    }

    /**
     * A milestone that a mod declares through {@link ModSetup#milestone} and reaches through its {@link Trigger}.
     */
    public static <T> Milestone<T> mod(Namespaced id, Class<T> payloadType) {
        return new Milestone<>(Identifier.of(id), Primitives.wrap(payloadType));
    }

    /**
     * Parses {@code id}.
     *
     * @see #mod(Namespaced, Class)
     */
    public static <T> Milestone<T> mod(String id, Class<T> payloadType) {
        return mod(Identifier.parse(id), payloadType);
    }

    @Nullable
    Identifier id() {
        return key() instanceof Identifier id ? id : null;
    }

    /**
     * Only the mod that declared the milestone holds this.
     */
    public static final class Trigger<T> {

        private final Milestone<T> milestone;

        Trigger(Milestone<T> milestone) {
            this.milestone = milestone;
        }

        public Milestone<T> milestone() {
            return milestone;
        }

        /**
         * Reaches a {@code Void} milestone without passing {@code null}.
         *
         * @throws IllegalStateException if this milestone carries a non-{@code Void} payload or setup has not returned
         */
        public void reach() {
            if (milestone.payloadType() != Void.class) {
                throw new IllegalStateException("Milestone " + milestone + " requires a "
                                + milestone.payloadType().getName() + " payload");
            }
            reach(null);
        }

        /**
         * Runs every mod's listeners for the milestone on the calling thread, in load order. It may be reached more
         * than once, and from several threads at once.
         *
         * @param payload the declared value, or null for a {@code Void} milestone
         * @throws IllegalStateException before every mod's setup has returned
         */
        public void reach(@Nullable T payload) {
            ForgeLifecycle lifecycle = ForgeLifecycle.current();
            if (lifecycle == null || !lifecycle.scheduler().reached(LaunchPasses.SETUP)) {
                throw new IllegalStateException("Milestone " + milestone
                                + " was reached before every mod's setup returned");
            }
            lifecycle.trigger(milestone, payload);
        }

    }

}
