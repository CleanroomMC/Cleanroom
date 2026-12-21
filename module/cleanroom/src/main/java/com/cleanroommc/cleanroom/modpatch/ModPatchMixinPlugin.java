/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.modpatch;

import com.cleanroommc.cleanroom.compatibility.CompatibilityConfig;

import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;

public final class ModPatchMixinPlugin implements IMixinConfigPlugin {

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return switch (mixinClassName.split("\\.")[5]) {
            case "betterrecords" -> CompatibilityConfig.MODS.betterRecords;
            case "codechickenlib" -> CompatibilityConfig.MODS.codeChickenLib;
            case "creativecore" -> CompatibilityConfig.MODS.creativeCore;
            case "custommainmenu" -> CompatibilityConfig.MODS.customMainMenu;
            case "lockdown" -> CompatibilityConfig.MODS.lockdown;
            case "mcjtylib" -> CompatibilityConfig.MODS.mcjtyLib;
            case "projectred_core" -> CompatibilityConfig.MODS.projectRedCore;
            case "waterpower" -> CompatibilityConfig.MODS.waterPower;
            case "xaeroplus" -> CompatibilityConfig.MODS.xaeroPlus;
            default ->
                throw new UnsupportedOperationException("Mod " + mixinClassName.split("\\.")[5] + " is not supported");
        };
    }

}
