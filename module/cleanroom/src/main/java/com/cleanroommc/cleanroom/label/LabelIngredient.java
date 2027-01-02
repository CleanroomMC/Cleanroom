/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.label;

import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntComparators;
import it.unimi.dsi.fastutil.ints.IntList;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.util.RecipeItemHelper;
import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.util.NonNullList;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.util.RecipeMatcher;
import net.minecraftforge.oredict.OreIngredient;

import java.util.ArrayList;
import java.util.List;

/**
 * Matches the items of one {@link Label} against the live index across reloads.
 * {@snippet lang = json:
 * { "type": "cleanroom:label", "label": "cleanroom:ingots/iron" }
 * }
 */
public class LabelIngredient extends Ingredient {

    private final Label<ItemStack> label;

    private volatile @Nullable Expanded expanded;

    public LabelIngredient(Label<ItemStack> label) {
        super(0);
        this.label = label;
    }

    public static LabelIngredient of(String id) {
        return of(Identifier.parse(id));
    }

    public static LabelIngredient of(Namespaced id) {
        Identifier key = Identifier.of(id);
        String ore = OreLabels.ore(key);
        return ore != null ? new OreIngredient(ore) : new LabelIngredient(Labels.ITEM.label(key));
    }

    public static LabelIngredient of(Label<ItemStack> label) {
        return of(label.id());
    }

    /**
     * Whether every ingredient in {@code ingredients} can currently use {@code RecipeItemHelper}. False when a label
     * holds an NBT test inspecting {@code display}, {@code ench}, or {@code Damage}, so reloads take effect in
     * shapeless recipes immediately.
     */
    public static boolean allSimple(List<Ingredient> ingredients) {
        for (int i = 0; i < ingredients.size(); i++) {
            if (!isSimpleIngredient(ingredients.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the stacks in {@code grid} match {@code ingredients} one-to-one once NBT tests run. Scans
     * {@code height * width} via {@code getStackInRowAndColumn} to match {@code ShapelessRecipes}.
     */
    public static boolean testsPass(InventoryCrafting grid, List<Ingredient> ingredients) {
        return testsPass(grid, ingredients, false);
    }

    /**
     * Variant of {@link #testsPass(InventoryCrafting, List)} allowing slot-indexed scanning (matching
     * {@code ShapelessOreRecipe}) or row-by-column scanning (matching {@code ShapelessRecipes}).
     */
    public static boolean testsPass(InventoryCrafting grid, List<Ingredient> ingredients, boolean bySlot) {
        boolean anyTested = false;
        for (int i = 0; i < ingredients.size(); i++) {
            if (isTestedIngredient(ingredients.get(i))) {
                anyTested = true;
                break;
            }
        }
        if (!anyTested) {
            return true;
        }
        List<ItemStack> stacks = new ArrayList<>();
        if (bySlot) {
            for (int i = 0; i < grid.getSizeInventory(); i++) {
                ItemStack stack = grid.getStackInSlot(i);
                if (!stack.isEmpty()) {
                    stacks.add(stack);
                }
            }
        } else {
            for (int row = 0; row < grid.getHeight(); row++) {
                for (int col = 0; col < grid.getWidth(); col++) {
                    ItemStack stack = grid.getStackInRowAndColumn(col, row);
                    if (!stack.isEmpty()) {
                        stacks.add(stack);
                    }
                }
            }
        }
        return RecipeMatcher.findMatches(stacks, ingredients) != null;
    }

    private static boolean isSimpleIngredient(Ingredient ingredient) {
        if (ingredient instanceof LabelIngredient label) {
            return label.isSimple();
        }
        if (ingredient instanceof CompoundIngredient compound) {
            for (Ingredient child : compound.getChildren()) {
                if (!isSimpleIngredient(child)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isTestedIngredient(Ingredient ingredient) {
        if (ingredient instanceof LabelIngredient label) {
            return label.tested();
        }
        if (ingredient instanceof CompoundIngredient compound) {
            for (Ingredient child : compound.getChildren()) {
                if (isTestedIngredient(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void distinct(List<ItemStack> stacks) {
        List<ItemStack> kept = new ArrayList<>(stacks.size());
        for (int i = 0; i < stacks.size(); i++) {
            ItemStack stack = stacks.get(i);
            boolean duplicate = false;
            for (int j = 0; j < kept.size(); j++) {
                if (ItemStack.areItemStacksEqual(kept.get(j), stack)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                kept.add(stack);
            }
        }
        stacks.clear();
        stacks.addAll(kept);
    }

    public Label<ItemStack> label() {
        return label;
    }

    @Override
    public ItemStack[] getMatchingStacks() {
        return expanded().stacks();
    }

    @Override
    public IntList getValidItemStacksPacked() {
        return expanded().packed();
    }

    @Override
    public boolean apply(@Nullable ItemStack input) {
        return input != null && label.has(input);
    }

    @Override
    public boolean isSimple() {
        return !label.labelable().live().hasSpecialNbtTest(label);
    }

    public boolean tested() {
        return label.labelable().live().hasTested(label);
    }

    @Override
    public boolean keys(Keys keys) {
        for (ItemStack stack : snapshot().elements()) {
            keys.accept(stack.getItem(), stack.getMetadata());
        }
        return true;
    }

    /**
     * Captures elements and tested flag from one consistent generation so {@link #expanded()} never mixes snapshots.
     */
    protected Snapshot snapshot() {
        LabelIndex<ItemStack> index = label.labelable().live();
        return new Snapshot(index.values(label), index.hasTested(label));
    }

    @Override
    protected void invalidate() {
        expanded = null;
    }

    private Expanded expanded() {
        Snapshot snap = snapshot();
        Expanded cached = expanded;
        if (cached != null && cached.from() == snap.elements()) {
            return cached;
        }
        List<ItemStack> elements = snap.elements();
        boolean tested = snap.tested();
        NonNullList<ItemStack> stacks = NonNullList.create();
        for (int i = 0; i < elements.size(); i++) {
            ItemStack stack = elements.get(i);
            if (stack.getMetadata() == Labels.WILDCARD) {
                stack.getItem().getSubItems(CreativeTabs.SEARCH, stacks);
            } else {
                stacks.add(stack);
            }
        }
        if (tested) {
            for (int i = 0; i < elements.size(); i++) {
                ItemStack stack = elements.get(i);
                if (stack.getMetadata() == Labels.WILDCARD) {
                    ItemStack example = new ItemStack(stack.getItem());
                    if (stack.getTagCompound() != null) {
                        example.setTagCompound(stack.getTagCompound().copy());
                    }
                    stacks.add(example);
                }
            }
        }
        IntArrayList ids = new IntArrayList(stacks.size());
        for (int i = 0; i < stacks.size(); i++) {
            ids.add(RecipeItemHelper.pack(stacks.get(i)));
        }
        ids.sort(IntComparators.NATURAL_COMPARATOR);
        if (tested) {
            stacks.removeIf(stack -> !apply(stack));
            distinct(stacks);
        }
        cached = new Expanded(elements, stacks.toArray(new ItemStack[0]), ids);
        expanded = cached;
        return cached;
    }

    protected record Snapshot(List<ItemStack> elements, boolean tested) {

        public Snapshot { }

    }

    private record Expanded(List<ItemStack> from, ItemStack[] stacks, IntList packed) { }

}
