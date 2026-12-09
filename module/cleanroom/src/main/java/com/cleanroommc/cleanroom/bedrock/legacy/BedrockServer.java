/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

public class BedrockServer extends BedrockClient {

    @Override
    public String getLaunchTarget() {
        return "net.minecraft.server.MinecraftServer";
    }

}
