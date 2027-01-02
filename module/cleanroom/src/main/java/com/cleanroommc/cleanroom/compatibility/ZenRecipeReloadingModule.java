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

import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.Set;

/**
 * ZenRecipeReloading undoes and repeats CraftTweaker's ore dictionary actions while the game runs, which
 * {@code OreDictionary} refuses. The writes of both mods go through hooks that let them pass then. ZenRecipeReloading
 * also takes ids out of {@code OreDictionary.stackToId}, which is empty, and gets an empty list instead of null.
 */
@Boot
@PatchModule(classes = ZenRecipeReloadingModule.TARGET)
public final class ZenRecipeReloadingModule extends CompatibilityTransformer {

    static final String ACTIONS = "crafttweaker/mc1120/actions/ActionOreDict";
    static final String CALLBACKS = "youyihj/zenrecipereloading/compat/vanilla/OreDictCallbacks$";
    static final String TARGET = CALLBACKS + "AddAll";
    private static final Set<String> TARGETS = Set.of(ACTIONS + "AddAll", ACTIONS + "AddItem", ACTIONS + "RemoveItem",
            TARGET, CALLBACKS + "AddItem", CALLBACKS + "RemoveItem");

    public ZenRecipeReloadingModule() {
        super("cleanroom:zenrecipereloading", TARGETS, editor -> editor.allMethods()
                        .on(InstructionMatch.call(null, "net/minecraftforge/oredict/OreDictionary", "registerOre",
                                "(Ljava/lang/String;Lnet/minecraft/item/ItemStack;)V", null))
                        .redirectToStatic(MOD_HOOKS, "craftTweakerRegisterOre",
                                "(Ljava/lang/String;Lnet/minecraft/item/ItemStack;)V")
                        .on(InstructionMatch.call(null, "net/minecraft/util/NonNullList", "remove",
                                "(Ljava/lang/Object;)Z", null))
                        .redirectToStatic(MOD_HOOKS, "craftTweakerRemoveOre", "(Ljava/util/List;Ljava/lang/Object;)Z")
                        .on(InstructionMatch.call(null, "net/minecraft/util/NonNullList", "removeIf",
                                "(Ljava/util/function/Predicate;)Z", null))
                        .redirectToStatic(MOD_HOOKS, "craftTweakerRemoveOres",
                                "(Ljava/util/List;Ljava/util/function/Predicate;)Z")
                        .on(InstructionMatch.call(null, "java/util/Map", "get",
                                "(Ljava/lang/Object;)Ljava/lang/Object;", null))
                        .redirectToStatic(MOD_HOOKS, "zenRecipeReloadingOreIds",
                                "(Ljava/util/Map;Ljava/lang/Object;)Ljava/lang/Object;"));
    }

}
