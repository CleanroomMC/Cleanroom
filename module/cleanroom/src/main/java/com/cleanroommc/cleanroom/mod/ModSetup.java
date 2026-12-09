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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.mod.lifecycle.Zone;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import net.minecraftforge.registries.IForgeRegistryEntry;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * What an entrypoint registers for its mod. Every method throws {@link IllegalStateException} once the entrypoint's
 * {@code setup} has returned, so all of a mod's registrations happen at one known point.
 * <p>
 * Subscribe to {@link MarshalRegistryEvent} here to register custom binary encodings.
 * Events, Forge's included, go through {@link com.cleanroommc.cleanroom.event.Events}.
 */
public interface ModSetup {

    /**
     * The mod's {@code mod.json}.
     */
    ModDescriptor descriptor();

    /**
     * Named after the mod's {@code name}.
     */
    Logger logger();

    /**
     * Runs the listener at this mod's turn of the milestone, once every mod before it in load order has had its turn.
     * Listeners for one milestone run in the order they were added.
     */
    <T> ModSetup lifecycle(Milestone<T> milestone, Consumer<? super T> listener);

    ModSetup lifecycle(Milestone<Void> milestone, Runnable listener);

    /**
     * Runs the amender after mods have added to the zone, at this mod's turn in load order. It sees what every mod
     * before it added and amended, Forge mods' postInit included, and may read and change all of it.
     * A mod that must see a later mod's additions declares it in {@code after}.
     *
     * @param zone one of {@link Zones}
     */
    ModSetup amend(Zone zone, Runnable amender);

    /**
     * Declares the milestone {@code modid:path}. Every mod's listeners for it are collected before it can be reached.
     *
     * @return the only way to reach it
     */
    <T> Milestone.Trigger<T> milestone(String path, Class<T> payloadType);

    /**
     * Registers a game object as {@code modid:name} when its registry fires {@code RegistryEvent.Register}.
     * An object that already has a registry name must use that same name.
     *
     * @param object called once, inside the registry event
     * @return a handle to the registered object that throws if read before registration
     */
    <T extends IForgeRegistryEntry<T>> Supplier<T> register(Class<T> type, String name, Supplier<? extends T> object);

    /**
     * Sets this mod's peer check once. Return null to accept a peer or a player-facing reason to reject it.
     * The check replaces the version policy from {@code mod.json}.
     */
    ModSetup networkCheck(Function<Peer, @Nullable String> check);

    /**
     * Receives each message other mods sent this mod, Forge mods included.
     */
    ModSetup communicate(Consumer<ModMessage> listener);

    /**
     * Sends a message to another mod, or nothing when that mod isn't loaded. A Cleanroom mod takes any value. A Forge
     * mod takes a {@code String}, {@code ItemStack}, {@code ResourceLocation}, {@code NBTTagCompound} or
     * {@link Function}. A {@code Function} replaces the class name Forge's function messages carry.
     *
     * @param value called at this mod's turn of {@link Milestone#OBJECTS}, after its listeners, and only when the
     *              message is sent
     */
    ModSetup communicate(String mod, String key, Supplier<?> value);

    /**
     * Runs {@code action} immediately when running on a physical client (including integrated servers).
     * Delegates to {@link com.cleanroommc.cleanroom.util.Sided#onClient(Runnable)}.
     * <p>
     * Pass an inline lambda or method reference directly so Cleanroom can strip the inactive side at classload time.
     */
    ModSetup onClient(Runnable action);

    /**
     * Runs {@code action} immediately when running on a physical dedicated server.
     * Delegates to {@link com.cleanroommc.cleanroom.util.Sided#onServer(Runnable)}.
     * <p>
     * Pass an inline lambda or method reference directly so Cleanroom can strip the inactive side at classload time.
     */
    ModSetup onServer(Runnable action);

}
