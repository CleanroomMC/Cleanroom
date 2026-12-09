/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import net.minecraft.client.Minecraft;
import net.minecraft.util.ResourceLocation;

record ImageInfo(ResourceLocation resource, int width, int height) {

    void release() {
        Minecraft.getMinecraft().getTextureManager().deleteTexture(this.resource);
    }

}
