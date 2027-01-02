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

import com.cleanroommc.cleanroom.label.legacy.BiomeLabels;
import com.cleanroommc.cleanroom.label.legacy.OreLabels;
import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import zone.rong.imaginebreaker.Index;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Biomes;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTException;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraftforge.common.BiomeDictionary;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

@ForgeTestRunner.Isolated
public class LabelCraftingAndLegacyTest {

    private static final Stratum CODE = Stratum.code("test", false);

    private static Item customItemA;
    private static Item customItemB;
    private static Item customItemC;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        BiomeDictionary.hasAnyType(Biomes.PLAINS);
        customItemA = register("item_a");
        customItemB = register("item_b");
        customItemC = register("item_c");
    }

    private static Item register(String path) {
        Item item = new Item().setHasSubtypes(true);
        ForgeRegistries.ITEMS.register(item.setRegistryName("labeltest", path));
        return item;
    }

    private static NBTTagCompound tag(String snbt) {
        try {
            return JsonToNBT.getTagFromJson(snbt);
        } catch (NBTException e) {
            throw new AssertionError("Bad SNBT: " + snbt, e);
        }
    }

    private static InventoryCrafting grid(int width, int height, ItemStack... stacks) {
        InventoryCrafting grid = new InventoryCrafting(new Container() {

                    @Override
                    public boolean canInteractWith(EntityPlayer player) {
                        return true;
                    }

                },
                width, height);
        for (int i = 0; i < stacks.length; i++) {
            grid.setInventorySlotContents(i, stacks[i]);
        }
        return grid;
    }

    @Test
    void shapelessRecipesBypassRecipeItemHelperWhenLabelAddsSpecialNbtTest() {
        Namespaced id = new Identifier("labeltest", "named_sword");
        Label<ItemStack> label = Labels.ITEM.label(id);
        LabelIngredient ingredient = new LabelIngredient(label);
        ShapelessRecipes vanilla = new ShapelessRecipes("", new ItemStack(Items.GOLD_INGOT), NonNullList.from(
                        Ingredient.EMPTY, ingredient, Ingredient.fromItem(Items.STICK)));
        ShapelessOreRecipe ore = new ShapelessOreRecipe(null, new ItemStack(Items.GOLD_INGOT), ingredient,
                Ingredient.fromItem(Items.STICK));

        // Before the label holds any special-key NBT test, it reports simple
        assertThat(ingredient.isSimple()).isTrue();

        LabelIndex<ItemStack> index = StrataFixture.bake(Labels.ITEM.vein(), List.of(new Deposit<>(id, CODE,
                        LabelEntry.builder(Labels.ITEM)
                                .add(new ItemStack(Items.IRON_SWORD, 1, Labels.WILDCARD),
                                        NbtTest.contains(tag("{display:{Name:\"Blade\"}}")))
                                .build())));
        Labels.ITEM.vein().apply(FMLCommonHandler.instance().getEffectiveSide(), index);

        assertThat(ingredient.isSimple()).isFalse();
        assertThat(LabelIngredient.allSimple(List.of(ingredient))).isFalse();

        ItemStack named = new ItemStack(Items.IRON_SWORD);
        named.setTagCompound(tag("{display:{Name:\"Blade\"}}"));
        ItemStack plain = new ItemStack(Items.IRON_SWORD);
        InventoryCrafting matching = grid(2, 2, named, new ItemStack(Items.STICK));
        InventoryCrafting nonMatching = grid(2, 2, plain, new ItemStack(Items.STICK));

        assertThat(vanilla.matches(matching, null)).isTrue();
        assertThat(vanilla.matches(nonMatching, null)).isFalse();
        assertThat(ore.matches(matching, null)).isTrue();
        assertThat(ore.matches(nonMatching, null)).isFalse();
    }

    @Test
    void expandedMatchingStacksCopyNbtDefensively() {
        Namespaced id = new Identifier("labeltest", "copied_nbt");
        Label<ItemStack> label = Labels.ITEM.label(id);
        LabelIndex<ItemStack> index = StrataFixture.bake(Labels.ITEM.vein(), List.of(new Deposit<>(id, CODE,
                        LabelEntry.builder(Labels.ITEM)
                                .add(new ItemStack(customItemA, 1, Labels.WILDCARD), NbtTest.contains(tag("{tier:3}")))
                                .build())));
        Labels.ITEM.vein().apply(FMLCommonHandler.instance().getEffectiveSide(), index);

        LabelIngredient ingredient = new LabelIngredient(label);
        ItemStack[] stacks = ingredient.getMatchingStacks();
        assertThat(stacks).isNotEmpty();
        stacks[0].getTagCompound().setInteger("tier", 99);
        assertThat(index.values(label).getFirst().getTagCompound().getInteger("tier")).isEqualTo(3);
    }

    @Test
    void editsToAnOreListWriteThrough() {
        String name = "labeltestIngot";
        OreDictionary.registerOre(name, new ItemStack(customItemA, 1, 0));
        OreDictionary.registerOre(name, new ItemStack(customItemB, 1, 0));
        NonNullList<ItemStack> ores = OreDictionary.getOres(name);
        assertThat(ores).hasSize(2);

        ores.add(0, new ItemStack(customItemC, 1, 0));
        assertThat(ores.getFirst().getItem()).isSameAs(customItemC);

        ItemStack replaced = ores.set(1, new ItemStack(customItemA, 1, 2));
        assertThat(replaced.getItem()).isSameAs(customItemA);
        assertThat(ores.get(1).getMetadata()).isEqualTo(2);

        ores.clear();
        assertThat(OreDictionary.getOres(name)).isEmpty();
    }

    @Test
    void aNullOreNameIsUnknownUntilAskedForAnId() {
        assertThat(OreDictionary.doesOreNameExist(null)).isFalse();
        assertThat(OreDictionary.getOres((String) null, false)).isEmpty();
        int id = OreDictionary.getOreID((String) null);
        assertThat(OreDictionary.getOreID((String) null)).isEqualTo(id);
        assertThat(OreDictionary.getOres((String) null)).isEmpty();
    }

    @Test
    void aWildcardOreMatchesEveryMeta() {
        String name = "labeltestWild";
        OreDictionary.registerOre(name, new ItemStack(customItemB, 1, Labels.WILDCARD));
        assertThat(OreDictionary.getOreIDs(new ItemStack(customItemB, 1, 7))).contains(OreDictionary.getOreID(name));
        assertThat(new OreIngredient(name).apply(new ItemStack(customItemB, 1, 7))).isTrue();
    }

    @Test
    void onlyRegistrationsAndLateWritesAreTakenOnceOresSettle() {
        ItemStack ore = new ItemStack(customItemB, 1, 0);
        ItemStack copper = new ItemStack(customItemA, 1, 5);
        OreDictionary.registerOre("blockCopper", copper);
        try {
            OreLabels.settle();
            OreDictionary.registerOre("afterSettleOre", ore);
            assertThatIllegalStateException().isThrownBy(() -> OreDictionary.getOres("afterSettleOre").clear());
            OreLabels.late(() -> {
                OreDictionary.registerOre("lateOre", ore);
                OreDictionary.registerOre("blockcopper", copper);
            });
        } finally {
            Index.get().set(null, Index.get().declaredField(OreLabels.class, "settled"), false);
        }
        assertThat(OreDictionary.getOreIDs(ore)).contains(OreDictionary.getOreID("afterSettleOre"));
        assertThat(OreDictionary.getOres("lateOre"))
                .singleElement()
                .satisfies(late -> assertThat(late.getItem()).isSameAs(customItemB));
        assertThat(OreDictionary.getOres("blockcopper"))
                .singleElement()
                .satisfies(alias -> assertThat(ItemStack.areItemStacksEqual(alias, copper)).isTrue());
    }

    @Test
    void biomeDictionaryUppercasesWithRootLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            BiomeDictionary.Type custom = BiomeDictionary.Type.getType("alpine_ridge");
            assertThat(custom.getName()).isEqualTo("ALPINE_RIDGE");
            assertThat(BiomeLabels.label(custom)).isEqualTo(new Identifier(Labels.SHARED, "alpine_ridge"));
        } finally {
            Locale.setDefault(previous);
        }
    }

}
