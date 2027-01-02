/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.network;

import net.minecraft.network.Packet;
import net.minecraft.network.play.client.CPacketPlaceRecipe;
import net.minecraft.network.play.client.CPacketRecipeInfo;
import net.minecraft.network.play.server.SPacketPlaceGhostRecipe;
import net.minecraft.network.play.server.SPacketRecipeBook;

public final class PacketHooks {

    private PacketHooks() { }

    /**
     * Whether {@code packet} belongs to the removed recipe book. Its classes stay for mods, unregistered, and sending
     * an unregistered packet fails the connection.
     */
    public static boolean removed(Packet<?> packet) {
        return packet instanceof CPacketRecipeInfo
                || packet instanceof CPacketPlaceRecipe
                || packet instanceof SPacketRecipeBook
                || packet instanceof SPacketPlaceGhostRecipe;
    }

}
