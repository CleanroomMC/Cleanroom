/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.common.crafting.CraftingIndex;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.LabelIngredient;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.api.set.objs.ObjSortedSet;
import com.cleanroommc.vectra.api.table.objs.ObjInt2ObjTable;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.common.crafting.IngredientNBT;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapedOreRecipe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.StringJoiner;

/**
 * Finds crafting recipes that take the same inputs.
 */
final class DuplicateRecipes {

    private static final Set<Class<?>> INGREDIENTS = Set.of(Ingredient.class, LabelIngredient.class,
            OreIngredient.class, IngredientNBT.class, CompoundIngredient.class);
    private static final String EVERY = "@*";
    private static final String NO_TAG = " without NBT";
    private static final String UNREADABLE = "\0";
    private static final ClassValue<Boolean> READABLE_RECIPE = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> declarer = CraftingIndex.matchesDeclarer(type);
            return declarer != null && UnifiedRecipes.REWRITTEN.contains(declarer);
        }

    };
    private static final ClassValue<Boolean> READABLE_INGREDIENT = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            Class<?> declarer = CraftingIndex.applyDeclarer(type);
            return declarer != null && INGREDIENTS.contains(declarer);
        }

    };

    private DuplicateRecipes() { }

    static void report(List<Recipe> recipes, List<String> problems) {
        Obj2ObjOrderedMap<Inputs, List<Namespaced>> byInputs = Obj2ObjMap.linked();
        CellCache cache = new CellCache();
        for (Recipe recipe : recipes) {
            IRecipe built = recipe.built();
            Inputs inputs = built == null ? null : inputs(built, null, cache);
            if (inputs != null) {
                byInputs.computeIfAbsent(inputs, _ -> new ArrayList<>()).add(recipe.id());
            }
        }
        byInputs.forEach((key, ids) -> {
            if (ids.size() > 1) {
                problems.add(names(ids) + " take the same inputs, so only one of them is ever crafted: " + key.shown());
            }
        });
    }

    static @Nullable Inputs inputs(IRecipe recipe, @Nullable List<@Nullable Ingredient> widened, CellCache cache) {
        if (!READABLE_RECIPE.get(recipe.getClass())) {
            return null;
        }
        List<Ingredient> raw = recipe.getIngredients();
        boolean shapeless = !(recipe instanceof IShapedRecipe);
        boolean counts = shapeless;
        for (int i = 0; counts && i < raw.size(); i++) {
            Ingredient replacement = widened == null ? null : widened.get(i);
            counts = (replacement == null ? raw.get(i) : replacement).isSimple();
        }
        String[] cells = new String[raw.size()];
        boolean allEmpty = true;
        boolean hasEmpty = false;
        for (int i = 0; i < cells.length; i++) {
            Ingredient replacement = widened == null ? null : widened.get(i);
            String cell = cache.get(replacement == null ? raw.get(i) : replacement, counts);
            if (cell == null) {
                return null;
            }
            if (cell.isEmpty()) {
                hasEmpty = true;
            } else {
                allEmpty = false;
            }
            cells[i] = cell;
        }
        if (allEmpty || (shapeless && hasEmpty)) {
            return null;
        }
        if (!(recipe instanceof IShapedRecipe shaped) || cells.length == 1) {
            Arrays.sort(cells);
            return new Inputs(counts ? "shapeless undamaged" : "shapeless", cells, "");
        }
        int width = shaped.getRecipeWidth();
        if (width <= 0 || cells.length != width * shaped.getRecipeHeight()) {
            return null;
        }
        String shape = "shaped " + width + "x" + shaped.getRecipeHeight();
        boolean mirrors = recipe instanceof ShapedRecipes || ((ShapedOreRecipe) recipe).isMirrored();
        if (mirrors) {
            for (int i = 0; i < cells.length; i++) {
                String left = cells[i];
                String right = cells[i - i % width + width - 1 - i % width];
                if (!left.equals(right)) {
                    if (right.compareTo(left) < 0) {
                        mirror(cells, width);
                    }
                    return new Inputs(shape, cells, " or its mirror");
                }
            }
        }
        return new Inputs(shape, cells, "");
    }

    private static void mirror(String[] cells, int width) {
        for (int row = 0; row < cells.length; row += width) {
            for (int i = row, j = row + width - 1; i < j; i++,j--) {
                String temporary = cells[i];
                cells[i] = cells[j];
                cells[j] = temporary;
            }
        }
    }

    private static @Nullable String cell(Ingredient ingredient, boolean counts) {
        if (ingredient == Ingredient.EMPTY) {
            return "";
        }
        ObjSortedSet<String> stacks = ObjSet.tree();
        if (!accepted(ingredient, counts, stacks) || stacks.isEmpty()) {
            return null;
        }
        StringJoiner cell = new StringJoiner(",");
        String every = null;
        for (String stack : stacks) {
            if (every != null && stack.startsWith(every)) {
                continue;
            }
            every = stack.endsWith(EVERY) ? stack.substring(0, stack.length() - 1) : null;
            cell.add(stack);
        }
        return cell.toString();
    }

    private static boolean accepted(Ingredient ingredient, boolean counts, ObjSortedSet<String> into) {
        Class<?> type = ingredient.getClass();
        if (counts ? !INGREDIENTS.contains(type) : !READABLE_INGREDIENT.get(type)) {
            return false;
        }
        if (ingredient instanceof CompoundIngredient compound) {
            for (Ingredient child : compound.getChildren()) {
                if (!accepted(child, counts, into)) {
                    return false;
                }
            }
            return true;
        }
        if (ingredient instanceof LabelIngredient label && label.tested()) {
            LabelIndex<ItemStack> index = Labels.ITEM.live();
            for (ItemStack stack : index.plain(label.label())) {
                into.add(name(stack.getItem(), stack.getMetadata()));
            }
            index.tested(label.label())
                    .forEach((name, stack) -> into.add(name(stack.getItem(), stack.getMetadata())
                                    + name.substring(Labels.ITEM.name(stack).length())));
            return true;
        }
        if (counts) {
            for (ItemStack stack : ingredient.getMatchingStacks()) {
                into.add(name(stack.getItem(), stack.getHasSubtypes() ? stack.getMetadata() : Labels.WILDCARD));
            }
            return true;
        }
        if (ingredient instanceof IngredientNBT nbt) {
            ItemStack stack = nbt.getStack();
            NBTTagCompound tag = stack.getItem().getNBTShareTag(stack);
            into.add(stack.getItem().getRegistryName() + "@" + stack.getItemDamage() + (tag == null ? NO_TAG : tag));
            return true;
        }
        if (ingredient instanceof LabelIngredient) {
            return ingredient.keys((item, meta) -> into.add(name(item, meta)));
        }
        for (ItemStack stack : ingredient.getMatchingStacksRaw()) {
            if (stack.isEmpty()) {
                return false;
            }
            into.add(name(stack.getItem(), stack.getMetadata()));
        }
        return true;
    }

    private static String name(Item item, int meta) {
        return item.getRegistryName() + (meta == Labels.WILDCARD ? EVERY : "@" + meta);
    }

    private static String names(List<Namespaced> ids) {
        List<String> names = ids.stream().map(Namespaced::toString).toList();
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    static final class CellCache {

        private final ObjInt2ObjTable<Item, String> names = ObjInt2ObjTable.create();
        private final Obj2ObjMap<Ingredient, String> normal = Obj2ObjMap.identity();
        private final Obj2ObjMap<Ingredient, String> counting = Obj2ObjMap.identity();

        @Nullable
        String get(Ingredient ingredient, boolean counts) {
            if (ingredient == Ingredient.EMPTY) {
                return "";
            }
            Obj2ObjMap<Ingredient, String> map = counts ? counting : normal;
            String cached = map.get(ingredient);
            if (cached != null) {
                return cached == UNREADABLE ? null : cached;
            }
            if (ingredient.getClass() == Ingredient.class) {
                ItemStack[] stacks = counts ? ingredient.getMatchingStacks() : ingredient.getMatchingStacksRaw();
                if (stacks.length == 1 && (counts || !stacks[0].isEmpty())) {
                    ItemStack stack = stacks[0];
                    int meta = counts && !stack.getHasSubtypes() ? Labels.WILDCARD : stack.getMetadata();
                    Item item = stack.getItem();
                    String single = names.computeIfAbsent(item, meta, DuplicateRecipes::name);
                    map.put(ingredient, single);
                    return single;
                }
            }
            String computed = cell(ingredient, counts);
            map.put(ingredient, computed == null ? UNREADABLE : computed);
            return computed;
        }

    }

    static final class Inputs {

        private static final int SHOWN_STACKS = 3;

        private final String shape;
        private final String[] cells;
        private final String suffix;
        private final int hash;

        private @Nullable String shown;

        Inputs(String shape, String[] cells, String suffix) {
            this.shape = shape;
            this.cells = cells;
            this.suffix = suffix;
            this.hash = 31 * (31 * shape.hashCode() + Arrays.hashCode(cells)) + suffix.hashCode();
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Inputs inputs
                    && shape.equals(inputs.shape)
                    && suffix.equals(inputs.suffix)
                    && Arrays.equals(cells, inputs.cells);
        }

        String shown() {
            String cached = shown;
            if (cached != null) {
                return cached;
            }
            List<String> out = new ArrayList<>(cells.length);
            for (String cell : cells) {
                List<String> stacks = cell.isEmpty() ? List.of("empty") : Arrays.asList(cell.split(","));
                out.add(stacks.size() <= SHOWN_STACKS
                                ? String.join(", ", stacks)
                                : String.join(", ", stacks.subList(0, SHOWN_STACKS)) + " and "
                                        + (stacks.size() - SHOWN_STACKS) + " more");
            }
            return shown = shape + " [" + String.join("] [", out) + "]" + suffix;
        }

    }

}
