/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.registry;

import org.jspecify.annotations.Nullable;

import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.registry.IThrowableEntity;

import java.util.UUID;

/**
 * What the server sent to the client about an entity that comes into view.
 *
 * @param world    the client's world
 * @param entityId the id the entity has on the server
 * @param uuid     the unique id the entity has on the server
 * @param thrower  who threw an {@link IThrowableEntity}, null for other entities or when the client doesn't see them
 * @param motionX  the motion of an {@link IThrowableEntity}, 0 for other entities. The same goes for the other two axes.
 */
public record EntitySpawn(World world,
        int entityId,
        UUID uuid,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        float headYaw,
        @Nullable Entity thrower,
        double motionX,
        double motionY,
        double motionZ) { }
