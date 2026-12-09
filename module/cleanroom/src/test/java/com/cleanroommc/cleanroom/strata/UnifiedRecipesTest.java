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

import com.cleanroommc.cleanroom.label.LabelEntry;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.LabelIngredient;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.unify.UnifyRules;
import com.cleanroommc.cleanroom.util.Identifier;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;

import java.util.Arrays;
import java.util.List;

import static com.cleanroommc.cleanroom.strata.StrataFixture.bake;
import static org.assertj.core.api.Assertions.assertThat;

class UnifiedRecipesTest {

    private static final String METAL = "\"labels\":[\"test:metal\"]";

    private static LabelIndex<ItemStack> index;

    /**
     * Two recipes with the same inputs, one that takes gold and one that takes and makes it
     */
    private final List<Recipe> original = List.of(recipe("gold", Items.GOLD_INGOT, 1, Items.GOLD_NUGGET), recipe("iron",
                    Items.IRON_INGOT, 1, Items.GOLD_NUGGET),
            recipe("stick", Items.STICK, 1, Items.GOLD_INGOT), recipe("both", Items.GOLD_INGOT, 2, Items.GOLD_INGOT,
                    Items.COAL));

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        index = bake(Labels.ITEM.vein(), List.of(new Deposit<>(new Identifier("test", "metal"), Stratum.code("test",
                                false),
                        LabelEntry.builder(Labels.ITEM)
                                .add(new ItemStack(Items.IRON_INGOT))
                                .add(new ItemStack(Items.GOLD_INGOT))
                                .build())));
    }

    private static Unification rules(String members) {
        return Unification.of(index, UnifyRules.read(JsonParser.parseString("{" + members + "}").getAsJsonObject()));
    }

    private static Recipe recipe(String name, Item output, int count, Item... inputs) {
        Ingredient[] ingredients = Arrays.stream(inputs).map(Ingredient::fromItem).toArray(Ingredient[]::new);
        ResourceLocation id = new ResourceLocation("mymod", name);
        return Recipe.code(id, new ShapelessRecipes("", new ItemStack(output, count), NonNullList.from(Ingredient.EMPTY,
                                ingredients)).setRegistryName(id));
    }

    private static List<String> names(List<Recipe> recipes) {
        return recipes.stream().map(recipe -> recipe.id().path()).toList();
    }

    @Test
    void theServerKeepsTheMainOutputsRecipeAndRewritesTheRest() {
        List<Recipe> out = UnifiedRecipes.apply(original, rules(METAL), true, true);
        assertThat(names(out)).containsExactly("iron", "stick", "both");
        assertThat(out.get(0).built()).isSameAs(original.get(1).built());
        assertThat(out.get(1).built()).isSameAs(original.get(2).built());
        IRecipe both = out.get(2).built();
        assertThat(both.getRegistryName()).hasToString("mymod:both");
        assertThat(both.getRecipeOutput())
                .returns(Items.IRON_INGOT, ItemStack::getItem)
                .returns(2, ItemStack::getCount);
        assertThat(both.getIngredients().getFirst()).isInstanceOfSatisfying(LabelIngredient.class,
                ingredient -> assertThat(ingredient.label().id()).hasToString("test:metal"));
        assertThat(both.getIngredients().getLast()).isSameAs(original.get(3).built().getIngredients().getLast());
    }

    @Test
    void aClientRewritesWhatTheServerSentAndDropsNothing() {
        List<Recipe> out = UnifiedRecipes.apply(original,
                rules(METAL + ",\"recipes\":{\"remove_patterns\":[\"mymod:stick\"]}"), false, true);
        assertThat(names(out)).containsExactly("gold", "iron", "stick", "both");
        assertThat(out.getFirst().built().getRecipeOutput().getItem()).isSameAs(Items.IRON_INGOT);
    }

    @Test
    void rewritesAreKeptWhileTheRulesStayAndUndoneWhenTheyGo() {
        Unification rules = rules(METAL);
        List<Recipe> first = UnifiedRecipes.apply(original, rules, true, true);
        List<Recipe> second = UnifiedRecipes.apply(first, rules, true, true);
        assertThat(second.getLast().built()).isSameAs(first.getLast().built());
        List<Recipe> lifted = UnifiedRecipes.apply(second, rules(""), true, true);
        assertThat(lifted.getLast().built()).isSameAs(original.getLast().built());
    }

    @Test
    void ignoredRecipesStayAsTheyAreAndRemovedOnesGo() {
        List<Recipe> out = UnifiedRecipes.apply(original,
                rules(METAL + ",\"recipes\":{\"ignore\":[\"mymod:both\"],\"remove_patterns\":[\"mymod:stick\"]}"), true,
                false);
        assertThat(names(out)).containsExactly("iron", "both");
        assertThat(out.getLast().built()).isSameAs(original.getLast().built());
    }

}
