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

import com.cleanroommc.cleanroom.compatibility.unify.UniDictScripts;
import com.cleanroommc.cleanroom.label.LabelIngredient;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.unify.Unification.Unified;
import com.cleanroommc.cleanroom.unify.UnifyRules;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.creativetab.CreativeTabs;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unifies crafting recipes as {@link VanillaRecipes} builds them.
 */
final class UnifiedRecipes {

    static final Set<Class<?>> REWRITTEN = Set.of(ShapedRecipes.class, ShapelessRecipes.class, ShapedOreRecipe.class,
            ShapelessOreRecipe.class);
    private static final Object LOCK = new Object();

    private static Obj2ObjMap<IRecipe, IRecipe> originals = Obj2ObjMap.identity();
    private static Obj2ObjMap<IRecipe, Rewrite> rewrites = Obj2ObjMap.identity();
    private static Obj2ObjMap<IRecipe, IRecipe> frozenOriginals = originals;
    private static Obj2ObjMap<IRecipe, Rewrite> frozenRewrites = rewrites;

    private UnifiedRecipes() { }

    static List<Recipe> apply(List<Recipe> recipes, boolean server, boolean keep) {
        return apply(recipes, Unification.live(), server, keep);
    }

    static List<Recipe> apply(List<Recipe> recipes, Unification unification, boolean server, boolean keep) {
        UnifyRules.Recipes rules = unification.rules().recipes();
        boolean crafting = !unification.unified().isEmpty() && unification.rules().integration("crafting");
        boolean removing = server && (!rules.remove().isEmpty() || !rules.removePatterns().isEmpty());
        synchronized (LOCK) {
            boolean scripted = server && UniDictScripts.any();
            if (!crafting && !removing && !scripted && originals.isEmpty()) {
                return recipes;
            }
            if (server && crafting && unification.rules().unidict()) {
                recipes = UniDictRecipes.apply(recipes, unification);
            }
            List<Entry> entries = new ArrayList<>(recipes.size());
            Map<Key, Entry> winners = new HashMap<>();
            Map<Namespaced, Ingredient> ingredients = new HashMap<>();
            Obj2ObjMap<Item, Boolean> singles = Obj2ObjMap.identity();
            DuplicateRecipes.CellCache cellCache = new DuplicateRecipes.CellCache();
            List<@Nullable Ingredient> widened = new ArrayList<>(9);
            int removed = 0;
            for (Recipe recipe : recipes) {
                if (removing && rules.removes(recipe.id())) {
                    removed++;
                    continue;
                }
                IRecipe built = recipe.built();
                IRecipe original = built == null ? null : originals.getOrDefault(built, built);
                Plan plan = crafting && original != null && !rules.ignores(recipe.id())
                        ? plan(original, unification, singles)
                        : null;
                Key key = null;
                if (server && plan != null) {
                    widened.clear();
                    for (Namespaced label : plan.cells()) {
                        widened.add(label == null
                                        ? null
                                        : ingredients.computeIfAbsent(label, UnifiedRecipes::ingredient));
                    }
                    DuplicateRecipes.Inputs inputs = DuplicateRecipes.inputs(original, widened, cellCache);
                    key = inputs == null ? null : new Key(plan.label().label(), inputs);
                }
                Entry entry = new Entry(recipe, original, plan, key, key == null
                                ? 0
                                : rank(original, unification, plan.label()));
                entries.add(entry);
                if (key != null) {
                    winners.merge(key, entry, (best, next) -> next.rank() < best.rank() ? next : best);
                }
            }
            Obj2ObjMap<IRecipe, IRecipe> nextOriginals = Obj2ObjMap.identity();
            Obj2ObjMap<IRecipe, Rewrite> nextRewrites = Obj2ObjMap.identity();
            List<Recipe> out = new ArrayList<>(entries.size());
            int dropped = 0;
            int rewritten = 0;
            for (Entry entry : entries) {
                Recipe recipe = entry.recipe();
                if (entry.key() != null && winners.get(entry.key()) != entry) {
                    dropped++;
                    continue;
                }
                IRecipe result = entry.original();
                if (entry.plan() != null && entry.plan().changes()) {
                    Rewrite rewrite = rewrites.get(entry.original());
                    if (rewrite == null || !rewrite.plan().same(entry.plan())) {
                        rewrite = new Rewrite(entry.plan(), rewrite(entry.original(), entry.plan(), ingredients));
                    }
                    result = rewrite.recipe();
                    nextOriginals.put(result, entry.original());
                    nextRewrites.put(entry.original(), rewrite);
                    rewritten++;
                }
                out.add(result == recipe.built() ? recipe : recipe.withBuilt(result));
            }
            if (scripted) {
                out = UniDictRecipes.scripted(out, unification);
            }
            if (keep) {
                originals = nextOriginals;
                rewrites = nextRewrites;
                if (server && rewritten + dropped + removed > 0) {
                    CleanroomLog.unify()
                            .info("[recipes] Unified {} recipe(s), left out {} duplicate(s) and removed {}", rewritten,
                                    dropped, removed);
                }
            }
            return out;
        }
    }

    static void freeze() {
        synchronized (LOCK) {
            frozenOriginals = originals;
            frozenRewrites = rewrites;
        }
    }

    static void revert() {
        synchronized (LOCK) {
            originals = frozenOriginals;
            rewrites = frozenRewrites;
        }
    }

    private static @Nullable Plan plan(IRecipe recipe, Unification unification, Obj2ObjMap<Item, Boolean> singles) {
        ItemStack output = recipe.getRecipeOutput();
        Unified label = REWRITTEN.contains(recipe.getClass()) ? unification.of(output) : null;
        if (label == null || UniDictRecipes.owns(unification.rules(), label)) {
            return null;
        }
        ItemStack main = unification.main(output);
        boolean changes = main != output;
        List<@Nullable Namespaced> cells = new ArrayList<>(recipe.getIngredients().size());
        for (Ingredient ingredient : recipe.getIngredients()) {
            boolean widens = ingredient.getClass() == Ingredient.class
                    && (recipe instanceof IShapedRecipe || ingredient.isSimple());
            Unified into = widens ? sole(ingredient, unification, singles) : null;
            cells.add(into == null ? null : into.label());
            changes |= into != null;
        }
        return new Plan(label, main, cells, changes);
    }

    private static @Nullable Unified sole(Ingredient ingredient, Unification unification,
            Obj2ObjMap<Item, Boolean> singles) {
        Unified out = null;
        for (ItemStack stack : ingredient.getMatchingStacksRaw()) {
            Unified label = unification.of(stack);
            if (label == null
                    && stack.getMetadata() == Labels.WILDCARD
                    && singles.computeIfAbsent(stack.getItem(), UnifiedRecipes::single)) {
                label = unification.of(new ItemStack(stack.getItem()));
            }
            if (label == null || out != null && label != out) {
                return null;
            }
            out = label;
        }
        return out;
    }

    private static boolean single(Item item) {
        if (item.getHasSubtypes() || new ItemStack(item).isItemStackDamageable()) {
            return false;
        }
        NonNullList<ItemStack> stacks = NonNullList.create();
        item.getSubItems(CreativeTabs.SEARCH, stacks);
        return stacks.stream().allMatch(stack -> stack.getItem() == item && stack.getMetadata() == 0);
    }

    private static long rank(IRecipe recipe, Unification unification, Unified label) {
        ItemStack output = recipe.getRecipeOutput();
        return ((long) unification.rank(output) << 1) | (label.isMain(output) ? 0 : 1);
    }

    private static IRecipe rewrite(IRecipe recipe, Plan plan, Map<Namespaced, Ingredient> ingredients) {
        NonNullList<Ingredient> inputs = NonNullList.withSize(recipe.getIngredients().size(), Ingredient.EMPTY);
        for (int i = 0; i < inputs.size(); i++) {
            Namespaced label = plan.cells().get(i);
            inputs.set(i, label == null
                            ? recipe.getIngredients().get(i)
                            : ingredients.computeIfAbsent(label, UnifiedRecipes::ingredient));
        }
        IRecipe out;
        if (recipe instanceof ShapedOreRecipe shaped) {
            CraftingHelper.ShapedPrimer primer = new CraftingHelper.ShapedPrimer();
            primer.width = shaped.getRecipeWidth();
            primer.height = shaped.getRecipeHeight();
            primer.mirrored = shaped.isMirrored();
            primer.input = inputs;
            out = new ShapedOreRecipe(group(shaped.getGroup()), plan.output(), primer);
        } else if (recipe instanceof ShapelessOreRecipe) {
            out = new ShapelessOreRecipe(group(recipe.getGroup()), inputs, plan.output());
        } else if (recipe instanceof ShapedRecipes shaped) {
            out = new ShapedRecipes(shaped.getGroup(), shaped.getRecipeWidth(), shaped.getRecipeHeight(), inputs,
                    plan.output());
        } else {
            out = new ShapelessRecipes(recipe.getGroup(), plan.output(), inputs);
        }
        return out.setRegistryName(recipe.getRegistryName());
    }

    private static Ingredient ingredient(Namespaced label) {
        String ore = OreLabels.ore(label);
        return ore != null ? new OreIngredient(ore) : new LabelIngredient(Labels.ITEM.label(label));
    }

    private static @Nullable ResourceLocation group(String group) {
        return group.isEmpty() ? null : new ResourceLocation(group);
    }

    private record Key(Namespaced label, DuplicateRecipes.Inputs inputs) { }

    private record Entry(Recipe recipe, @Nullable IRecipe original, @Nullable Plan plan, @Nullable Key key, long rank)
    { }

    private record Plan(Unified label, ItemStack output, List<@Nullable Namespaced> cells, boolean changes) {

        boolean same(Plan other) {
            return label.label().equals(other.label.label())
                    && ItemStack.areItemStacksEqual(output, other.output)
                    && cells.equals(other.cells);
        }

    }

    private record Rewrite(Plan plan, IRecipe recipe) { }

}
