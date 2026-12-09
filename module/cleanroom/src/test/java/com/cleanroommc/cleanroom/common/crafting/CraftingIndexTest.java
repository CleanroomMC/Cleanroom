/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.crafting;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.common.crafting.IngredientNBT;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;
import net.minecraftforge.registries.IForgeRegistryEntry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

public class CraftingIndexTest {

    private static final Container CONTAINER = new Container() {

        @Override
        public boolean canInteractWith(EntityPlayer player) {
            return true;
        }

    };
    private static final String[] ORES = {
            "logWood", "plankWood", "stickWood", "ingotIron", "ingotGold", "gemDiamond", "dustRedstone", "dye",
            "blockGlass", "cobblestone", "stone", "string", "chest", "leather", "paper"
    };

    private static ItemStack result;
    private static List<IRecipe> recipes;
    private static List<ItemStack> stacks;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        assertThat(CraftingManager.getRecipe(new ResourceLocation("chest"))).isNotNull();
        result = new ItemStack(Items.DIAMOND);
        recipes = new ArrayList<>();
        CraftingManager.REGISTRY.forEach(recipes::add);
        recipes.addAll(generated(new Random(112)));
        recipes.addAll(synthetic());
        stacks = new ArrayList<>();
        for (IRecipe recipe : recipes) {
            for (Ingredient ingredient : recipe.getIngredients()) {
                for (ItemStack stack : ingredient.getMatchingStacks()) {
                    stacks.add(stack.copy());
                }
            }
        }
        for (Item item : Item.REGISTRY) {
            stacks.add(new ItemStack(item, 1, 0));
            stacks.add(new ItemStack(item, 1, 3));
        }
    }

    /**
     * Recipes over a few dozen items, so grids often fit several of them.
     */
    private static List<IRecipe> generated(Random random) {
        List<Item> items = new ArrayList<>();
        Item.REGISTRY.forEach(items::add);
        Collections.shuffle(items, random);
        items = items.subList(0, 48);
        List<IRecipe> generated = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            int kind = random.nextInt(10);
            boolean ore = kind == 5 || kind == 9;
            if (kind < 6) {
                int width = 1 + random.nextInt(random.nextInt(8) == 0 ? 4 : 3);
                int height = 1 + random.nextInt(random.nextInt(8) == 0 ? 4 : 3);
                NonNullList<Ingredient> cells = NonNullList.withSize(width * height, Ingredient.EMPTY);
                for (int cell = 0; cell < cells.size(); cell++) {
                    if (random.nextInt(4) != 0) {
                        cells.set(cell, ingredient(random, items, ore));
                    }
                }
                if (ore) {
                    CraftingHelper.ShapedPrimer primer = new CraftingHelper.ShapedPrimer();
                    primer.width = width;
                    primer.height = height;
                    primer.mirrored = random.nextBoolean();
                    primer.input = cells;
                    generated.add(new ShapedOreRecipe(null, result, primer));
                } else {
                    generated.add(new ShapedRecipes("", width, height, cells, result));
                }
            } else {
                NonNullList<Ingredient> inputs = NonNullList.create();
                for (int count = 1 + random.nextInt(random.nextInt(8) == 0 ? 12 : 9); count > 0; count--) {
                    inputs.add(ingredient(random, items, ore));
                }
                generated.add(ore
                                ? new ShapelessOreRecipe(null, inputs, result)
                                : new ShapelessRecipes("", result, inputs));
            }
        }
        return generated;
    }

    private static Ingredient ingredient(Random random, List<Item> items, boolean ore) {
        if (ore && random.nextBoolean()) {
            return new OreIngredient(ORES[random.nextInt(ORES.length)]);
        }
        int meta = random.nextInt(3) == 0 ? OreDictionary.WILDCARD_VALUE : random.nextInt(4);
        return Ingredient.fromStacks(new ItemStack(items.get(random.nextInt(items.size())), 1, meta));
    }

    private static List<IRecipe> synthetic() {
        Ingredient bone = new Ingredient() {

            @Override
            public boolean apply(@Nullable ItemStack stack) {
                return stack != null && stack.getItem() == Items.BONE;
            }

        };
        Ingredient stickOrEmpty = new Ingredient() {

            @Override
            public boolean apply(@Nullable ItemStack stack) {
                return stack == null || stack.isEmpty() || stack.getItem() == Items.STICK;
            }

        };
        Ingredient woolNbt = new IngredientNBT(new ItemStack(Blocks.WOOL, 1, 3)) { };
        Ingredient logOrCoal = new CompoundIngredient(List.of(new OreIngredient("logWood"),
                Ingredient.fromItem(Items.COAL))) { };
        return List.of(new ShapedOreRecipe(null, result, "PS", " P", 'P', "plankWood", 'S', "stickWood"),
                new ShapedOreRecipe(null, result, "PS", " P", 'P', "ingotGold", 'S', "stickWood").setMirrored(false),
                new ShapedOreRecipe(null, result, "   ", " D ", "   ", 'D', "gemDiamond"), new ShapedOreRecipe(null,
                        result, "IIII", "I  I", "I  I", "IIII", 'I', "ingotIron"),
                new ShapelessOreRecipe(null, result, "dye", Items.PAPER, "stickWood"), new ShapelessOreRecipe(null,
                        result, Collections.nCopies(12, "cobblestone").toArray()),
                shaped(2, 1, woolNbt, logOrCoal), shaped(2, 2, bone, Ingredient.fromItem(Items.FLINT), Ingredient.EMPTY,
                        bone),
                shaped(1, 2, stickOrEmpty, Ingredient.fromItem(Items.FEATHER)), shaped(1, 1, Ingredient.EMPTY),
                new ShapelessRecipes("", result, of(Ingredient.fromStacks(new ItemStack(Items.DYE, 1, 4)), bone)),
                new ShapelessRecipes("", result, of()), new ShapedRecipes("", 1, 1,
                        of(Ingredient.fromItem(Items.SLIME_BALL)), result) {

                    @Override
                    public boolean matches(InventoryCrafting grid, @Nullable World world) {
                        return grid.getStackInRowAndColumn(0, 0).getItem() == Items.SLIME_BALL;
                    }

                },
                new NarrowedPattern() {

                    @Override
                    public boolean matches(InventoryCrafting grid, @Nullable World world) {
                        return grid.getStackInSlot(grid.getSizeInventory() - 1).getItem() == Items.MAGMA_CREAM;
                    }

                },
                new NarrowedPattern(), new AnyStick());
    }

    private static ShapedRecipes shaped(int width, int height, Ingredient... cells) {
        return new ShapedRecipes("", width, height, of(cells), result);
    }

    private static NonNullList<Ingredient> of(Ingredient... ingredients) {
        NonNullList<Ingredient> list = NonNullList.create();
        Collections.addAll(list, ingredients);
        return list;
    }

    private static InventoryCrafting grid(int width, int height) {
        return new InventoryCrafting(CONTAINER, width, height);
    }

    private static boolean matches(IRecipe recipe, InventoryCrafting grid) {
        try {
            return recipe.matches(grid, null);
        } catch (RuntimeException e) {
            // RecipesMapExtending reads map data from the world
            return false;
        }
    }

    private static ItemStack pick(Ingredient ingredient, Random random) {
        if (ingredient == Ingredient.EMPTY) {
            return ItemStack.EMPTY;
        }
        ItemStack[] matching = ingredient.getMatchingStacks();
        return matching.length == 0 ? random(random) : matching[random.nextInt(matching.length)].copy();
    }

    private static ItemStack random(Random random) {
        return stacks.get(random.nextInt(stacks.size())).copy();
    }

    /**
     * A grid built to match {@code recipe}, sometimes with one slot changed.
     */
    private static void fill(InventoryCrafting grid, IRecipe recipe, Random random) {
        int width = grid.getWidth();
        int height = grid.getHeight();
        List<Ingredient> ingredients = recipe.getIngredients();
        if (recipe instanceof IShapedRecipe shaped
                && shaped.getRecipeWidth() <= width
                && shaped.getRecipeHeight() <= height) {
            int recipeWidth = shaped.getRecipeWidth();
            int offsetX = random.nextInt(width - recipeWidth + 1);
            int offsetY = random.nextInt(height - shaped.getRecipeHeight() + 1);
            boolean mirror = random.nextBoolean();
            for (int y = 0; y < shaped.getRecipeHeight(); y++) {
                for (int x = 0; x < recipeWidth; x++) {
                    Ingredient cell = ingredients.get((mirror ? recipeWidth - 1 - x : x) + y * recipeWidth);
                    grid.setInventorySlotContents(offsetX + x + (offsetY + y) * width, pick(cell, random));
                }
            }
        } else if (!(recipe instanceof IShapedRecipe)
                && !ingredients.isEmpty()
                && ingredients.size() <= width * height) {
            List<Integer> slots = new ArrayList<>();
            for (int slot = 0; slot < width * height; slot++) {
                slots.add(slot);
            }
            Collections.shuffle(slots, random);
            for (int i = 0; i < ingredients.size(); i++) {
                grid.setInventorySlotContents(slots.get(i), pick(ingredients.get(i), random));
            }
        } else {
            noise(grid, random);
        }
        if (random.nextInt(3) == 0) {
            int slot = random.nextInt(width * height);
            grid.setInventorySlotContents(slot, random.nextBoolean() ? ItemStack.EMPTY : random(random));
        }
    }

    private static void noise(InventoryCrafting grid, Random random) {
        for (int slot = 0; slot < grid.getSizeInventory(); slot++) {
            if (random.nextInt(3) == 0) {
                grid.setInventorySlotContents(slot, random(random));
            }
        }
    }

    @Test
    void candidatesHoldEveryRecipeAScanMatchesInOrder() {
        CraftingIndex index = CraftingIndex.of(recipes);
        Random random = new Random(1122);
        int matched = 0;
        for (int round = 0; round < 20_000; round++) {
            int size = 1 + random.nextInt(5);
            InventoryCrafting grid = grid(size, size == 5 ? 1 + random.nextInt(5) : size);
            if (random.nextInt(10) == 0) {
                noise(grid, random);
            } else if (random.nextInt(50) != 0) {
                fill(grid, recipes.get(random.nextInt(recipes.size())), random);
            }
            List<IRecipe> candidates = new ArrayList<>();
            index.candidates(grid).forEach(candidates::add);
            List<IRecipe> expected = new ArrayList<>();
            for (IRecipe recipe : recipes) {
                if (matches(recipe, grid)) {
                    expected.add(recipe);
                }
            }
            assertThat(candidates).as("round %d", round).containsAll(expected).doesNotHaveDuplicates();
            assertThat(candidates).isSortedAccordingTo((a, b) -> Integer.compare(recipes.indexOf(a),
                    recipes.indexOf(b)));
            matched += expected.isEmpty() ? 0 : 1;
        }
        assertThat(recipes).hasSizeGreaterThan(500);
        assertThat(matched).isGreaterThan(5_000);
    }

    @Test
    void readsKnownCellsWhenAnIngredientAcceptsMoreThanItNames() {
        Ingredient widened = new Ingredient(new ItemStack(Items.STICK)) {

            @Override
            public boolean apply(@Nullable ItemStack stack) {
                return stack != null
                        && (stack.getItem() == Items.STICK || stack.getItem() == Item.getItemFromBlock(Blocks.BARRIER));
            }

            @Override
            public boolean keys(Keys keys) {
                return super.keys(keys);
            }

        };
        IRecipe recipe = shaped(2, 1, widened, Ingredient.fromItem(Items.FLINT));
        CraftingIndex index = CraftingIndex.of(List.of(recipe));
        InventoryCrafting grid = grid(3, 3);
        grid.setInventorySlotContents(4, new ItemStack(Blocks.BARRIER));
        grid.setInventorySlotContents(5, new ItemStack(Items.FLINT));

        assertThat(index.find(grid, null)).isSameAs(recipe);
    }

    private static class NarrowedPattern extends IForgeRegistryEntry.Impl<IRecipe> implements PatternRecipe {

        @Override
        public CraftingPattern pattern() {
            return new CraftingPattern.Shapeless(List.of(Ingredient.fromItem(Items.MAGMA_CREAM)));
        }

        @Override
        public boolean matches(InventoryCrafting grid, @Nullable World world) {
            int count = 0;
            for (int slot = 0; slot < grid.getSizeInventory(); slot++) {
                ItemStack stack = grid.getStackInSlot(slot);
                if (!stack.isEmpty() && stack.getItem() != Items.MAGMA_CREAM) {
                    return false;
                }
                count += stack.isEmpty() ? 0 : 1;
            }
            return count == 1;
        }

        @Override
        public ItemStack getCraftingResult(InventoryCrafting grid) {
            return result.copy();
        }

        @Override
        public boolean canFit(int width, int height) {
            return true;
        }

        @Override
        public ItemStack getRecipeOutput() {
            return result;
        }

    }

    private static final class AnyStick extends IForgeRegistryEntry.Impl<IRecipe> implements IRecipe {

        @Override
        public boolean matches(InventoryCrafting grid, @Nullable World world) {
            for (int slot = 0; slot < grid.getSizeInventory(); slot++) {
                if (grid.getStackInSlot(slot).getItem() == Items.STICK) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public ItemStack getCraftingResult(InventoryCrafting grid) {
            return result.copy();
        }

        @Override
        public boolean canFit(int width, int height) {
            return true;
        }

        @Override
        public ItemStack getRecipeOutput() {
            return result;
        }

    }

}
