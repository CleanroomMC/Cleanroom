/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.unify;

import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.event.StrataReloadedEvent;
import com.cleanroommc.cleanroom.strata.event.VeinReloadedEvent;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.FurnaceRecipes;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Writes the unified labels, crafting recipes and smelting recipes to the file {@code cleanroom.unify.digest} names
 * (or {@code unify-digest.txt} when set to {@code true}). A dedicated server writes when its Strata reload completes,
 * and a client writes once its remote server's Strata sync batch applies. A server and its client built the same
 * outputs when their files are equal.
 */
public final class UnifyDigest {

    private static final String DEFAULT_FILE = "unify-digest.txt";

    private static @Nullable String path;
    private static boolean initialized;
    private static boolean written;

    private UnifyDigest() { }

    public static void init() {
        init(System.getProperty("cleanroom.unify.digest"));
    }

    public static void init(@Nullable String target) {
        if (target == null || target.isBlank() || "false".equalsIgnoreCase(target)) {
            return;
        }
        path = "true".equalsIgnoreCase(target) ? DEFAULT_FILE : target;
        if (!initialized) {
            initialized = true;
            Events.on(StrataReloadedEvent.class).listen(UnifyDigest::serverReloaded);
            Events.on(VeinReloadedEvent.class).listen(UnifyDigest::clientSynced);
        }
    }

    private static void serverReloaded(StrataReloadedEvent event) {
        if (event.side().isServer() && FMLCommonHandler.instance().getSide().isServer()) {
            write();
        }
    }

    private static void clientSynced(VeinReloadedEvent event) {
        FMLCommonHandler fml = FMLCommonHandler.instance();
        if (event.side().isClient()
                && event.vein() == Labels.ITEM.vein()
                && fml.getMinecraftServerInstance() == null
                && fml.getClientToServerNetworkManager() != null) {
            write();
        }
    }

    private static void write() {
        String output = path;
        if (written || output == null) {
            return;
        }
        written = true;
        List<String> lines = new ArrayList<>();
        Unification unification = Unification.live();
        List<String> labels = unification.unified()
                .stream()
                .map(label -> label.label() + " " + stack(label.main()) + " " + stacks(label.elements()))
                .sorted()
                .toList();
        lines.add("labels " + labels.size());
        lines.addAll(labels);
        List<String> recipes = new ArrayList<>();
        for (IRecipe recipe : ForgeRegistries.RECIPES.getValuesCollection()) {
            String inputs = recipe.getIngredients()
                    .stream()
                    .map(UnifyDigest::ingredient)
                    .collect(Collectors.joining(" "));
            recipes.add(recipe.getRegistryName() + " " + recipe.getClass().getName() + " "
                            + stack(recipe.getRecipeOutput()) + " <- " + inputs);
        }
        recipes.sort(null);
        lines.add("recipes " + recipes.size());
        lines.addAll(recipes);
        List<String> smelting = FurnaceRecipes.instance()
                .getSmeltingList()
                .entrySet()
                .stream()
                .map(entry -> stack(entry.getKey()) + " -> " + stack(entry.getValue()))
                .sorted()
                .toList();
        lines.add("smelting " + smelting.size());
        lines.addAll(smelting);
        try {
            Files.write(Path.of(output), lines);
            CleanroomLog.unify().info("Wrote the unification digest to {}", output);
        } catch (IOException e) {
            CleanroomLog.unify().error("Couldn't write the unification digest to {}", output, e);
        }
    }

    private static String ingredient(Ingredient ingredient) {
        return ingredient == Ingredient.EMPTY ? "_" : "[" + stacks(List.of(ingredient.getMatchingStacks())) + "]";
    }

    private static String stacks(List<ItemStack> stacks) {
        return stacks.stream().map(UnifyDigest::stack).collect(Collectors.joining(","));
    }

    private static String stack(ItemStack stack) {
        String out = stack.getItem().getRegistryName() + "@" + stack.getMetadata() + "x" + stack.getCount();
        return stack.hasTagCompound() ? out + stack.getTagCompound() : out;
    }

}
