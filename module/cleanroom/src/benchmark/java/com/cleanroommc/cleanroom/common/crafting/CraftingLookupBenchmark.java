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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Bootstrap;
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
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;
import net.minecraftforge.registries.IForgeRegistryEntry;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Cost of finding the recipe for a crafting grid. {@code scan} tries every recipe as vanilla does.
 * {@code index} is {@link CraftingIndex}. {@code build} is the index's cost after every registry or ore change.
 * <p>
 * The vanilla set is the game's own recipes. The larger sets add generated recipes over thousands of items and ore
 * names, shaped like a big pack's: mostly ore recipes in 3x3 boxes, a common core of ingots and plates, and 1% custom
 * recipes that read the whole grid. A hit grid holds a recipe's full pattern somewhere in the grid. A partial grid
 * holds only some of its stacks, as a player sees while filling the grid.
 * <p>
 * Needs the 1.12.2 client jar for vanilla's recipes, passed as {@code -jvmArgsAppend -Dassets=<path>}.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class CraftingLookupBenchmark {

    private static final Set<Class<?>> PLAIN = Set.of(ShapedRecipes.class, ShapelessRecipes.class,
            ShapedOreRecipe.class, ShapelessOreRecipe.class);
    private static final Container CONTAINER = new Container() {

        @Override
        public boolean canInteractWith(EntityPlayer player) {
            return true;
        }

    };

    @Benchmark
    public @Nullable IRecipe scan(Grids grids) {
        InventoryCrafting grid = grids.next();
        for (IRecipe recipe : grids.recipes) {
            if (recipe.matches(grid, null)) {
                return recipe;
            }
        }
        return null;
    }

    @Benchmark
    public @Nullable IRecipe index(Grids grids) {
        return grids.index.find(grids.next(), null);
    }

    @Benchmark
    @OutputTimeUnit(TimeUnit.MILLISECONDS)
    public CraftingIndex build(Recipes recipes) {
        return CraftingIndex.of(recipes.list);
    }

    @State(Scope.Benchmark)
    public static class Recipes {

        @Param({ "vanilla", "10000", "40000" }) public String set;

        private List<IRecipe> list;

        private static List<IRecipe> vanilla() throws IOException {
            String assets = System.getProperty("assets");
            if (assets == null) {
                throw new IllegalStateException("Pass the 1.12.2 client jar with -jvmArgsAppend -Dassets=<path>");
            }
            List<IRecipe> recipes = new ArrayList<>();
            CraftingManager.REGISTRY.forEach(recipes::add);
            try (FileSystem jar = FileSystems.newFileSystem(Path.of(assets)); Stream<Path> files = Files.walk(
                    jar.getPath("/assets/minecraft/recipes"))) {
                for (Path file : files.filter(path -> path.toString().endsWith(".json")).sorted().toList()) {
                    JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                    String type = json.get("type").getAsString();
                    recipes.add("crafting_shaped".equals(type)
                                    ? ShapedRecipes.deserialize(json)
                                    : ShapelessRecipes.deserialize(json));
                }
            }
            return recipes;
        }

        private static List<IRecipe> modded(int count, Random random) {
            int items = Math.max(1_000, count / 5);
            List<Item> registered = new ArrayList<>(items);
            for (int i = 0; i < items; i++) {
                Item item = new Item().setHasSubtypes(random.nextInt(5) == 0);
                ForgeRegistries.ITEMS.register(item.setRegistryName(new ResourceLocation("bench_item_" + i)));
                registered.add(item);
            }
            List<String> ores = new ArrayList<>(items / 8);
            for (int i = 0; i < items / 8; i++) {
                String ore = "benchOre" + i;
                for (int entries = 1 + random.nextInt(3); entries > 0; entries--) {
                    OreDictionary.registerOre(ore, stack(registered, random));
                }
                ores.add(ore);
            }
            List<IRecipe> recipes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                ItemStack result = stack(registered, random);
                int kind = random.nextInt(100);
                if (kind == 0) {
                    recipes.add(new Custom(registered.get(random.nextInt(items)), result));
                } else if (kind < 76) {
                    recipes.add(shaped(kind < 56, registered, ores, result, random));
                } else {
                    NonNullList<Ingredient> inputs = NonNullList.create();
                    boolean ore = kind < 90;
                    for (int n = 1 + random.nextInt(1 + random.nextInt(9)); n > 0; n--) {
                        inputs.add(ingredient(ore, registered, ores, random));
                    }
                    recipes.add(ore
                                    ? new ShapelessOreRecipe(null, inputs, result)
                                    : new ShapelessRecipes("", result, inputs));
                }
            }
            return recipes;
        }

        private static IRecipe shaped(boolean ore, List<Item> items, List<String> ores, ItemStack result,
                Random random) {
            int box = random.nextInt(20);
            int width = box < 10 ? 3 : box < 13 ? 2 : box < 16 ? 1 + random.nextInt(3) : 1;
            int height = box < 10 ? 3 : box < 13 ? 2 : box < 16 ? 1 + random.nextInt(3) : 1 + random.nextInt(3);
            NonNullList<Ingredient> cells = NonNullList.withSize(width * height, Ingredient.EMPTY);
            for (int cell = 0; cell < cells.size(); cell++) {
                if (cells.size() == 1 || random.nextInt(10) >= 3) {
                    cells.set(cell, ingredient(ore, items, ores, random));
                }
            }
            if (!ore) {
                return new ShapedRecipes("", width, height, cells, result);
            }
            CraftingHelper.ShapedPrimer primer = new CraftingHelper.ShapedPrimer();
            primer.width = width;
            primer.height = height;
            primer.input = cells;
            return new ShapedOreRecipe(null, result, primer);
        }

        /**
         * A few common ingredients take a large share, as ingots, plates and sticks do in a pack.
         */
        private static Ingredient ingredient(boolean ore, List<Item> items, List<String> ores, Random random) {
            if (ore && random.nextBoolean()) {
                return new OreIngredient(ores.get(random.nextInt(random.nextInt(5) < 2 ? 50 : ores.size())));
            }
            return Ingredient.fromStacks(stack(items, random));
        }

        private static ItemStack stack(List<Item> items, Random random) {
            Item item = items.get(random.nextInt(random.nextInt(5) < 2 ? 100 : items.size()));
            return new ItemStack(item, 1, item.getHasSubtypes() ? random.nextInt(16) : 0);
        }

        @Setup
        public void setUp() throws IOException {
            System.setProperty("forge.disableVanillaGameData", "false");
            Bootstrap.register();
            list = vanilla();
            if (!"vanilla".equals(set)) {
                list.addAll(modded(Integer.parseInt(set) - list.size(), new Random(1122)));
            }
            CraftingIndex index = CraftingIndex.of(list);
            System.out.printf("%n%d recipes, %d tried on every lookup%n", index.size(), index.scanned());
        }

    }

    @State(Scope.Benchmark)
    public static class Grids {

        @Param({ "2", "3", "4", "9" }) public int size;
        @Param({ "hit", "partial" }) public String query;

        private IRecipe[] recipes;
        private CraftingIndex index;
        private InventoryCrafting[] grids;
        private int next;

        private static ItemStack pick(Ingredient ingredient, Random random) {
            ItemStack[] matching = ingredient.getMatchingStacks();
            return matching.length == 0 ? ItemStack.EMPTY : matching[random.nextInt(matching.length)].copy();
        }

        /**
         * @return the slots filled, in the order a player would fill them
         */
        private static List<Integer> fill(InventoryCrafting grid, IRecipe recipe, Random random) {
            List<Integer> filled = new ArrayList<>();
            List<Ingredient> ingredients = recipe.getIngredients();
            int width = grid.getWidth();
            if (recipe instanceof IShapedRecipe shaped) {
                int recipeWidth = shaped.getRecipeWidth();
                int offsetX = random.nextInt(width - recipeWidth + 1);
                int offsetY = random.nextInt(grid.getHeight() - shaped.getRecipeHeight() + 1);
                for (int y = 0; y < shaped.getRecipeHeight(); y++) {
                    for (int x = 0; x < recipeWidth; x++) {
                        Ingredient cell = ingredients.get(x + y * recipeWidth);
                        if (cell != Ingredient.EMPTY) {
                            int slot = offsetX + x + (offsetY + y) * width;
                            grid.setInventorySlotContents(slot, pick(cell, random));
                            filled.add(slot);
                        }
                    }
                }
            } else {
                List<Integer> slots = new ArrayList<>();
                for (int slot = 0; slot < grid.getSizeInventory(); slot++) {
                    slots.add(slot);
                }
                Collections.shuffle(slots, random);
                for (int i = 0; i < ingredients.size(); i++) {
                    grid.setInventorySlotContents(slots.get(i), pick(ingredients.get(i), random));
                    filled.add(slots.get(i));
                }
            }
            return filled;
        }

        @Setup
        public void setUp(Recipes set) {
            recipes = set.list.toArray(new IRecipe[0]);
            index = CraftingIndex.of(set.list);
            boolean partial = "partial".equals(query);
            List<IRecipe> sources = new ArrayList<>();
            for (IRecipe recipe : recipes) {
                long stacks = recipe.getIngredients().stream().filter(cell -> cell != Ingredient.EMPTY).count();
                if (PLAIN.contains(recipe.getClass()) && recipe.canFit(size, size) && (!partial || stacks > 1)) {
                    sources.add(recipe);
                }
            }
            Random random = new Random(size);
            grids = new InventoryCrafting[1024];
            int indexed = 0;
            for (int i = 0; i < grids.length; i++) {
                InventoryCrafting grid = new InventoryCrafting(CONTAINER, size, size);
                List<Integer> filled = fill(grid, sources.get(random.nextInt(sources.size())), random);
                if (partial) {
                    for (int slot : filled.subList(1 + random.nextInt(filled.size() - 1), filled.size())) {
                        grid.setInventorySlotContents(slot, ItemStack.EMPTY);
                    }
                }
                IRecipe expected = scan(grid);
                if (index.find(grid, null) != expected) {
                    throw new IllegalStateException("The index disagrees with the scan on grid " + i);
                }
                for (IRecipe _ : index.candidates(grid)) {
                    indexed++;
                }
                grids[i] = grid;
            }
            System.out.printf("%nCandidates per grid: %.1f of %d%n", indexed / (double) grids.length, recipes.length);
        }

        private @Nullable IRecipe scan(InventoryCrafting grid) {
            for (IRecipe recipe : recipes) {
                if (recipe.matches(grid, null)) {
                    return recipe;
                }
            }
            return null;
        }

        private InventoryCrafting next() {
            return grids[next++ & grids.length - 1];
        }

    }

    /**
     * Stands for a mod's own recipe class, which reads the whole grid.
     */
    private static final class Custom extends IForgeRegistryEntry.Impl<IRecipe> implements IRecipe {

        private final Item item;
        private final ItemStack result;

        private Custom(Item item, ItemStack result) {
            this.item = item;
            this.result = result;
        }

        @Override
        public boolean matches(InventoryCrafting grid, @Nullable World world) {
            int found = 0;
            for (int slot = 0; slot < grid.getSizeInventory(); slot++) {
                ItemStack stack = grid.getStackInSlot(slot);
                if (!stack.isEmpty() && (stack.getItem() != item || ++found > 1)) {
                    return false;
                }
            }
            return found == 1;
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
