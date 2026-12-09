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

import com.cleanroommc.cleanroom.compatibility.unify.ModUnification;
import com.cleanroommc.cleanroom.compatibility.unify.ModUnification.RecipeCell;
import com.cleanroommc.cleanroom.compatibility.unify.UniDictConfig;
import com.cleanroommc.cleanroom.compatibility.unify.UniDictScripts;
import com.cleanroommc.cleanroom.label.LabelIngredient;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.unify.Unification.Unified;
import com.cleanroommc.cleanroom.unify.UnifyRules;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2CharMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jspecify.annotations.Nullable;

import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.util.math.MathHelper;
import net.minecraftforge.oredict.OreIngredient;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Unifies crafting recipes the way UniDict 3 does, for rules that come from its config. Recipes for one ore name whose
 * inputs add up to the same key fold into the first one by owner, whatever their shape, output count or NBT. That one
 * is made again from the first match of each input, under an id such as {@code unidict:ingottin_x9_size.1}.
 * <p>
 * The new recipes hold JSON, so clients get them like any file recipe.
 */
final class UniDictRecipes {

    private UniDictRecipes() { }

    /**
     * Whether UniDict's rules unify {@code label}. A label a pack adds by id has no ore name for UniDict to know.
     */
    static boolean owns(UnifyRules rules, Unified label) {
        return rules.unidict() && label.kind() != null;
    }

    static List<Recipe> apply(List<Recipe> recipes, Unification unification) {
        UnifyRules.Recipes rules = unification.rules().recipes();
        List<Recipe> out = new ArrayList<>(recipes.size());
        Set<Namespaced> ids = new HashSet<>();
        Obj2ObjOrderedMap<Unified, Map<Integer, List<IRecipe>>> groups = Obj2ObjMap.linked();
        for (Recipe recipe : recipes) {
            IRecipe built = recipe.built();
            // A replacement already occupies its generated slot
            // Number the original groups before masking that slot
            if (edited(recipe)) {
                out.add(recipe);
                continue;
            }
            Unified label = built == null
                    || rules.ignores(recipe.id())
                    || ModUnification.recipeShaped(built.getClass().getName()) == null
                    ? null
                    : contained(built.getRecipeOutput(), unification);
            int key = label == null ? 0 : key(cells(built), unification);
            if (key == 0) {
                out.add(recipe);
                ids.add(recipe.id());
            } else {
                groups.computeIfAbsent(label, _ -> new TreeMap<>())
                        .computeIfAbsent(key, _ -> new ArrayList<>())
                        .add(built);
            }
        }
        List<Recipe> made = new ArrayList<>();
        groups.forEach((label, keys) -> keys.values().forEach(same -> {
            same.sort(byOwner(unification));
            made.add(make(same.getFirst(), label, unification, ids));
        }));
        add(out, made);
        return out;
    }

    /**
     * Applies {@code mods.unidict} script calls. UniDict removes recipes by the kind of their output once its own are
     * registered, then adds the templates' recipes.
     */
    static List<Recipe> scripted(List<Recipe> recipes, Unification unification) {
        UniDictScripts.Scripted scripts = UniDictScripts.of(unification);
        Obj2ObjOrderedMap<Namespaced, Recipe> made = Obj2ObjMap.linked();
        for (UniDictScripts.Template template : scripts.templates()) {
            for (UniDictScripts.Resource resource : scripts.resources(template)) {
                Recipe recipe = make(template, resource);
                made.put(recipe.id(), recipe);
            }
        }
        List<Recipe> out = new ArrayList<>(recipes.size() + made.size());
        for (Recipe recipe : recipes) {
            IRecipe built = recipe.built();
            if (edited(recipe)
                    || !made.containsKey(recipe.id())
                            && (built == null || !scripts.removes("crafting", built.getRecipeOutput()))) {
                out.add(recipe);
            }
        }
        add(out, new ArrayList<>(made.asMap().values()));
        return out;
    }

    private static boolean edited(Recipe recipe) {
        return recipe.id().namespace().equals("unidict") && VanillaRecipes.state.edits.containsKey(recipe.id());
    }

    private static void add(List<Recipe> out, List<Recipe> made) {
        // What code did to a recipe's id after startup stays
        made.removeIf(UniDictRecipes::edited);
        out.addAll(VanillaRecipes.build(made, false));
    }

    private static Recipe make(UniDictScripts.Template template, UniDictScripts.Resource resource) {
        JsonObject json = new JsonObject();
        Function<Object, JsonObject> named = input -> json(switch (input) {
            case String kind -> kind + resource.name();
            case UniDictScripts.Ore ore -> ore.name();
            default -> input;
        });
        ItemStack output = resource.kinds().get(template.output()).copy();
        output.setCount(MathHelper.clamp(template.count(), 1, output.getMaxStackSize()));
        String name = template.output() + resource.name() + ".x";
        if (template.shaped()) {
            name += output.getCount() + "_shape." + pattern(json, template.inputs(), named);
        } else {
            Object[] inputs = template.inputs()[0];
            shapeless(json, Arrays.asList(inputs), named);
            name += template.count() + "_size." + inputs.length;
        }
        return recipe(new Identifier("unidict", name + ".template"), json, template.shaped(), output);
    }

    private static Recipe make(IRecipe recipe, Unified label, Unification unification, Set<Namespaced> ids) {
        List<@Nullable RecipeCell> cells = cells(recipe);
        int size = recipe.getIngredients().size();
        String type = recipe.getClass().getName();
        boolean wasShaped = Boolean.TRUE.equals(ModUnification.recipeShaped(type));
        boolean shaped = size == 9 || size != 1 && wasShaped;
        JsonObject json = new JsonObject();
        String shape;
        if (shaped) {
            int width = wasShaped ? ModUnification.recipeSide(recipe, false) : 3;
            int height = wasShaped ? ModUnification.recipeSide(recipe, true) : 3;
            // An IndustrialCraft 2 recipe keeps the ore names it was made with
            boolean unify = !ModUnification.isIc2Recipe(type);
            shape = "_shape." + pattern(json, cells, width, height, unify, unification);
        } else {
            List<Object> inputs = new ArrayList<>(cells.size());
            for (RecipeCell cell : cells) {
                inputs.add(cell == null ? null : input(cell, false, unification));
            }
            shape = "_size." + shapeless(json, inputs, UniDictRecipes::json);
        }
        ItemStack output = label.main().copy();
        output.setCount(recipe.getRecipeOutput().getCount());
        Namespaced id = new Identifier("unidict", label.kind() + label.resource() + "_x" + output.getCount() + shape);
        json.addProperty("group", id.toString());
        // UniDict numbers a taken id on top of the last try, as in _2_3
        for (int next = 2; !ids.add(id); next++) {
            id = Identifier.parse(id + "_" + next);
        }
        return recipe(id, json, shaped, output);
    }

    private static Recipe recipe(Namespaced id, JsonObject json, boolean shaped, ItemStack output) {
        JsonObject result = json(output);
        result.addProperty("count", output.getCount());
        json.addProperty("type", shaped ? "forge:ore_shaped" : "forge:ore_shapeless");
        json.add("result", result);
        return new Recipe(id, JsonDialect.writeBytes(json), null, null);
    }

    private static @Nullable Unified contained(ItemStack stack, Unification unification) {
        Unified label = unification.of(stack);
        return label != null && label.kind() != null ? label : null;
    }

    /**
     * UniDict's comparator. It never says that an element comes later, and it ties different items of one owner, so
     * which of three or more recipes wins depends on the sort seeing the same answers.
     */
    private static Comparator<IRecipe> byOwner(Unification unification) {
        return (left, right) -> {
            ItemStack a = left.getRecipeOutput();
            ItemStack b = right.getRecipeOutput();
            return (a.getItem() == b.getItem()
                    ? a.getItemDamage() < b.getItemDamage()
                    : unification.rank(a) < unification.rank(b))
                    ? -1
                    : 0;
        };
    }

    private static int shapeless(JsonObject json, List<?> inputs, Function<Object, JsonObject> named) {
        JsonArray ingredients = new JsonArray();
        for (Object input : inputs) {
            if (input != null) {
                ingredients.add(named.apply(input));
            }
        }
        json.add("ingredients", ingredients);
        return ingredients.size();
    }

    private static int key(List<@Nullable RecipeCell> cells, Unification unification) {
        int key = 0;
        for (RecipeCell cell : cells) {
            if (cell != null && !cell.first().isEmpty()) {
                Unified label = contained(cell.first(), unification);
                key += 31 * Math.max(0, UniDictConfig.key(label == null ? cell.first() : label.main()));
            }
        }
        return key;
    }

    /**
     * Lays the inputs out in the smallest square that holds them, one letter per distinct input. Returns the letters.
     */
    private static String pattern(JsonObject json, List<@Nullable RecipeCell> cells, int width, int height,
            boolean unify, Unification unification) {
        Object[][] grid = new Object[height][width];
        for (int i = 0; i < Math.min(cells.size(), width * height); i++) {
            RecipeCell cell = cells.get(i);
            Object input = cell == null ? null : input(cell, unify, unification);
            if (input != null) {
                grid[i / width][i % width] = input;
            }
        }
        return pattern(json, grid, UniDictRecipes::json);
    }

    private static String pattern(JsonObject json, Object[][] grid, Function<Object, JsonObject> named) {
        int root = 0;
        for (int y = 0; y < grid.length; y++) {
            for (int x = 0; x < grid[y].length; x++) {
                if (grid[y][x] != null) {
                    root = Math.max(root, Math.max(x, y) + 1);
                }
            }
        }
        Obj2CharMap<Object> letters = Obj2CharMap.create();
        JsonObject keys = new JsonObject();
        JsonArray rows = new JsonArray();
        StringBuilder shape = new StringBuilder();
        for (int y = 0; y < root; y++) {
            StringBuilder row = new StringBuilder(root);
            for (int x = 0; x < root; x++) {
                Object input = y < grid.length && x < grid[y].length ? grid[y][x] : null;
                if (input == null) {
                    row.append(' ');
                    continue;
                }
                Object same = input instanceof ItemStack stack ? UniDictConfig.key(stack) : input;
                char letter = letters.computeIfAbsent(same, _ -> {
                    char next = (char) ('A' + letters.size());
                    keys.add(String.valueOf(next), named.apply(input));
                    return next;
                });
                row.append(letter);
            }
            rows.add(row.toString());
            shape.append(row);
        }
        json.add("pattern", rows);
        json.add("key", keys);
        return shape.toString();
    }

    /**
     * What the new recipe takes for a cell, an ore name, a label's id or a stack. Null for an input nothing matches.
     *
     * @param unify whether the unified name of the input wins over the name the recipe was made with
     */
    private static @Nullable Object input(RecipeCell cell, boolean unify, Unification unification) {
        boolean stacks = unification.rules().legacyStackInputs();
        Unified label = contained(cell.first(), unification);
        if (cell.name() != null && (unify ? label == null : !stacks)) {
            return cell.name();
        }
        if (label != null) {
            return stacks ? label.main() : label.kind() + label.resource();
        }
        return cell.first().isEmpty() ? null : cell.first();
    }

    private static JsonObject json(Object input) {
        JsonObject json = new JsonObject();
        switch (input) {
            case ItemStack stack -> {
                json.addProperty("item", stack.getItem().getRegistryName().toString());
                json.addProperty("data", stack.getItemDamage());
            }
            case Namespaced label -> {
                json.addProperty("type", "cleanroom:label");
                json.addProperty("label", label.toString());
            }
            default -> {
                json.addProperty("type", "forge:ore_dict");
                json.addProperty("ore", (String) input);
            }
        }
        return json;
    }

    private static List<@Nullable RecipeCell> cells(IRecipe recipe) {
        if (ModUnification.isIc2Recipe(recipe.getClass().getName())) {
            return ModUnification.ic2Cells(recipe);
        }
        List<@Nullable RecipeCell> cells = new ArrayList<>(recipe.getIngredients().size());
        for (Ingredient ingredient : recipe.getIngredients()) {
            Object name = switch (ingredient) {
                case OreIngredient ore -> ore.getOreName();
                case LabelIngredient label -> label.label().id();
                default -> null;
            };
            ItemStack[] matching = ingredient.getMatchingStacks();
            cells.add(name == null && matching.length == 0
                            ? null
                            : new RecipeCell(matching.length == 0 ? ItemStack.EMPTY : matching[0], name));
        }
        return cells;
    }

}
