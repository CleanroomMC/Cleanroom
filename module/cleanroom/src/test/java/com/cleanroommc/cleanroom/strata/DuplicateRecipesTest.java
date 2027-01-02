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
import com.cleanroommc.cleanroom.label.NbtTest;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.unify.UnifyRules;

import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.IngredientNBT;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapedOreRecipe;

import java.util.ArrayList;
import java.util.List;

import static com.cleanroommc.cleanroom.strata.StrataFixture.bake;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;

/**
 * Which recipes count as taking the same inputs, and what unification does to them.
 */
// Applies its own labels to the game's index
@ForgeTestRunner.Isolated
class DuplicateRecipesTest {

    private static final Ingredient EMPTY = Ingredient.EMPTY;
    private static final ResourceLocation METAL = label("metal");
    private static final ResourceLocation PICKAXES = label("pickaxes");
    private static final ResourceLocation BOTH = label("both");
    private static final ResourceLocation NEW_TOOLS = label("new_tools");
    private static final ResourceLocation TOOLS = label("tools");
    private static final ResourceLocation SHARP = label("sharp");
    private static final ResourceLocation BLUNT = label("blunt");

    private static LabelIndex<ItemStack> index;
    private static Ingredient stick;
    private static Ingredient coal;
    /**
     * Takes a pickaxe of any damage
     */
    private static Ingredient pickaxe;
    /**
     * Takes only an undamaged one
     */
    private static Ingredient fresh;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        stick = Ingredient.fromItem(Items.STICK);
        coal = Ingredient.fromItem(Items.COAL);
        pickaxe = Ingredient.fromItem(Items.IRON_PICKAXE);
        fresh = Ingredient.fromStacks(new ItemStack(Items.IRON_PICKAXE));
        NBTTagCompound sharp = new NBTTagCompound();
        sharp.setInteger("sharp", 1);
        ItemStack every = every(Items.IRON_PICKAXE);
        index = bake(Labels.ITEM.vein(), List.of(label(METAL, new ItemStack(Items.IRON_INGOT),
                                new ItemStack(Items.GOLD_INGOT)),
                        label(PICKAXES, every), label(BOTH, every, new ItemStack(Items.IRON_PICKAXE)), label(NEW_TOOLS,
                                new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.GOLDEN_PICKAXE)),
                        label(TOOLS, new ItemStack(Items.STONE_PICKAXE), every, every(Items.GOLDEN_PICKAXE)), entry(
                                SHARP, LabelEntry.builder(Labels.ITEM).add(every, NbtTest.contains(sharp))),
                        entry(BLUNT, LabelEntry.builder(Labels.ITEM).add(every, NbtTest.excluding(sharp)))));
        Labels.ITEM.vein().apply(FMLCommonHandler.instance().getEffectiveSide(), index);
    }

    private static ResourceLocation label(String path) {
        return new ResourceLocation("test", path);
    }

    private static Deposit<LabelEntry<ItemStack>> label(ResourceLocation id, ItemStack... stacks) {
        LabelEntry.Builder<ItemStack> entry = LabelEntry.builder(Labels.ITEM);
        for (ItemStack stack : stacks) {
            entry.add(stack);
        }
        return entry(id, entry);
    }

    private static Deposit<LabelEntry<ItemStack>> entry(ResourceLocation id, LabelEntry.Builder<ItemStack> entry) {
        return new Deposit<>(id, Stratum.code("test", false), entry.build());
    }

    private static ItemStack every(Item item) {
        return new ItemStack(item, 1, OreDictionary.WILDCARD_VALUE);
    }

    private static Ingredient of(ResourceLocation label) {
        return new LabelIngredient(Labels.ITEM.label(label));
    }

    private static Ingredient any(Ingredient... parts) {
        return new CompoundIngredient(List.of(parts)) { };
    }

    private static IRecipe shaped(int width, Ingredient... cells) {
        return shaped(Items.ARROW, width, cells);
    }

    private static IRecipe shaped(Item output, int width, Ingredient... cells) {
        return new ShapedRecipes("", width, cells.length / width, NonNullList.from(EMPTY, cells),
                new ItemStack(output));
    }

    private static IRecipe shapeless(Item output, Ingredient... inputs) {
        return new ShapelessRecipes("", new ItemStack(output), NonNullList.from(EMPTY, inputs));
    }

    private static IRecipe ore(String row, boolean mirrored) {
        return new ShapedOreRecipe(null, new ItemStack(Items.ARROW), row, 'a', Items.STICK, 'b',
                Items.COAL).setMirrored(mirrored);
    }

    private static List<Recipe> named(IRecipe... recipes) {
        List<Recipe> named = new ArrayList<>();
        for (IRecipe recipe : recipes) {
            ResourceLocation id = new ResourceLocation("mymod", String.valueOf((char) ('a' + named.size())));
            named.add(Recipe.code(id, recipe.getRegistryName() == null ? recipe.setRegistryName(id) : recipe));
        }
        return named;
    }

    private static boolean same(IRecipe first, IRecipe second) {
        List<String> problems = new ArrayList<>();
        DuplicateRecipes.report(named(first, second), problems);
        return !problems.isEmpty();
    }

    /**
     * What stays of {@code recipes} once {@code label} and the metals unify.
     */
    private static List<IRecipe> unify(ResourceLocation label, IRecipe... recipes) {
        UnifyRules rules = UnifyRules.read(JsonParser.parseString("{\"labels\":[\"" + METAL + "\",\"" + label + "\"]}")
                        .getAsJsonObject());
        return UnifiedRecipes.apply(named(recipes), Unification.of(index, rules), true, false)
                .stream()
                .map(Recipe::built)
                .toList();
    }

    private static boolean crafts(List<IRecipe> recipes, ItemStack... stacks) {
        Container container = mock(Container.class);
        InventoryCrafting grid = new InventoryCrafting(container, 3, 3);
        for (int i = 0; i < stacks.length; i++) {
            grid.setInventorySlotContents(i, stacks[i]);
        }
        return recipes.stream().anyMatch(recipe -> recipe.matches(grid, null));
    }

    private static boolean craftsDamaged(List<IRecipe> recipes) {
        return crafts(recipes, new ItemStack(Items.IRON_PICKAXE, 1, 7), new ItemStack(Items.STICK));
    }

    private static @Nullable String key(Ingredient ingredient) {
        DuplicateRecipes.Inputs inputs = DuplicateRecipes.inputs(shaped(2, ingredient, stick), null,
                new DuplicateRecipes.CellCache());
        return inputs == null ? null : inputs.shown();
    }

    @Test
    void gridsCompareWithTheirMirrorAndEmptyEdges() {
        assertThat(same(shaped(2, stick, coal), shaped(2, coal, stick))).isTrue();
        assertThat(same(ore("ab", true), ore("ba", true))).isTrue();
        assertThat(same(ore("ab", false), ore("ab", false))).isTrue();
        assertThat(same(ore("ab", false), ore("ba", false))).isFalse();
        // The vanilla recipe also takes the mirror, so its inputs differ
        assertThat(same(ore("ab", false), shaped(2, stick, coal))).isFalse();
        // An empty edge limits where a grid fits, and the mirror flips it too
        assertThat(same(shaped(3, stick, EMPTY, EMPTY), shaped(1, stick))).isFalse();
        assertThat(same(shaped(3, stick, EMPTY, EMPTY), shaped(3, EMPTY, EMPTY, stick))).isTrue();
    }

    @Test
    void shapelessRecipesIgnoreOrderAndMatchASingleCell() {
        assertThat(same(shapeless(Items.ARROW, stick, coal, stick), shapeless(Items.ARROW, coal, stick,
                        stick))).isTrue();
        assertThat(same(shapeless(Items.ARROW, stick, coal, stick), shapeless(Items.ARROW, stick, coal))).isFalse();
        assertThat(same(shaped(1, pickaxe), shapeless(Items.ARROW, pickaxe))).isTrue();
        // A stick is a simple ingredient, whose shapeless recipe turns renamed and enchanted ones away
        assertThat(same(shaped(1, stick), shapeless(Items.ARROW, stick))).isFalse();
    }

    @Test
    void ingredientsHaveOneKeyPerSetOfStacksTheyTake() {
        String every = key(pickaxe);
        assertThat(List.of(Ingredient.fromStacks(new ItemStack(Items.IRON_PICKAXE), every(Items.IRON_PICKAXE)),
                of(PICKAXES), of(BOTH), any(fresh, of(PICKAXES)), any(of(SHARP), of(PICKAXES))))
                .extracting(DuplicateRecipesTest::key)
                .containsOnly(every);
        ItemStack tagged = new ItemStack(Items.IRON_PICKAXE);
        tagged.setTagCompound(new NBTTagCompound());
        tagged.getTagCompound().setInteger("mode", 1);
        assertThat(List.of(pickaxe, fresh, Ingredient.fromStacks(every(Items.IRON_PICKAXE),
                        new ItemStack(Items.IRON_INGOT)),
                of(SHARP), of(BLUNT), new IngredientNBT(new ItemStack(Items.IRON_PICKAXE)) { },
                new IngredientNBT(every(Items.IRON_PICKAXE)) { }, new IngredientNBT(tagged) { }))
                .extracting(DuplicateRecipesTest::key)
                .doesNotContainNull()
                .doesNotHaveDuplicates();
        assertThat(key(new IngredientNBT(tagged.copy()) { })).isEqualTo(key(new IngredientNBT(tagged) { }));
    }

    @Test
    void anIngredientThatCannotBeReadHasNoKeyAndKeepsItsRecipe() {
        Ingredient own = new Ingredient(every(Items.IRON_PICKAXE)) {

            @Override
            public boolean apply(ItemStack stack) {
                return super.apply(stack) && !stack.isItemDamaged();
            }

        };
        assertThat(key(own)).isNull();
        assertThat(key(any(fresh, own))).isNull();
        // An empty stack lets the cell stay empty
        assertThat(key(Ingredient.fromStacks(new ItemStack(Items.IRON_PICKAXE), ItemStack.EMPTY))).isNull();
        assertThat(unify(METAL, shaped(Items.IRON_INGOT, 2, own, stick), shaped(Items.GOLD_INGOT, 2, own,
                        stick))).hasSize(2);
    }

    /**
     * The exact recipe outranks the wildcard one, since it already makes the main element.
     */
    @Test
    void aRecipeThatTakesDamagedToolsOutlivesAnExactOne() {
        OreDictionary.registerOre("wildcardTestPickaxe", every(Items.IRON_PICKAXE));
        for (Ingredient wildcard : List.of(pickaxe, of(PICKAXES), new OreIngredient("wildcardTestPickaxe"), any(fresh,
                        pickaxe))) {
            List<IRecipe> out = unify(METAL, shaped(Items.IRON_INGOT, 2, fresh, stick), shaped(Items.GOLD_INGOT, 2,
                            wildcard, stick));
            assertThat(out).hasSize(2);
            assertThat(craftsDamaged(out)).isTrue();
        }
        // A shapeless recipe of simple ingredients turns damaged stacks away
        IRecipe simple = shapeless(Items.IRON_INGOT, of(PICKAXES), stick);
        assertThat(craftsDamaged(List.of(simple))).isFalse();
        assertThat(craftsDamaged(unify(METAL, simple, shapeless(Items.GOLD_INGOT, pickaxe, stick)))).isTrue();
    }

    @Test
    void recipesWithTheSameInputsUnifyIntoOne() {
        assertThat(unify(METAL, shaped(Items.IRON_INGOT, 2, pickaxe, stick), shaped(Items.GOLD_INGOT, 2, of(PICKAXES),
                        stick))).hasSize(1);
        IRecipe sharp = shapeless(Items.IRON_INGOT, of(SHARP), stick);
        assertThat(unify(METAL, sharp, shapeless(Items.GOLD_INGOT, of(SHARP), stick))).hasSize(1);
        assertThat(unify(METAL, sharp, shapeless(Items.GOLD_INGOT, of(BLUNT), stick))).hasSize(2);
    }

    @Test
    void aRewriteKeepsTakingDamagedTools() {
        // This label holds only new tools, so it can't stand in for every one
        List<IRecipe> narrow = unify(NEW_TOOLS, shaped(Items.GOLD_INGOT, 2, pickaxe, stick));
        assertThat(narrow.getFirst().getIngredients().getFirst()).isSameAs(pickaxe);
        assertThat(craftsDamaged(narrow)).isTrue();
        List<IRecipe> wide = unify(TOOLS, shaped(Items.GOLD_INGOT, 2, pickaxe, stick));
        assertThat(wide.getFirst().getIngredients().getFirst()).isInstanceOf(LabelIngredient.class);
        assertThat(craftsDamaged(wide)).isTrue();
        assertThat(crafts(wide, new ItemStack(Items.GOLDEN_PICKAXE, 1, 3), new ItemStack(Items.STICK))).isTrue();
        // A shapeless recipe of labels turns damaged tools away, so only its output changes
        List<IRecipe> shapeless = unify(TOOLS, shapeless(Items.GOLD_INGOT, pickaxe, stick));
        assertThat(shapeless.getFirst().getRecipeOutput().getItem()).isSameAs(Items.IRON_INGOT);
        assertThat(craftsDamaged(shapeless)).isTrue();
    }

}
