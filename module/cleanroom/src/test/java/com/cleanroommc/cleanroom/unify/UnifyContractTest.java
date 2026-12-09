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

import com.cleanroommc.cleanroom.label.LabelEntry;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.entity.item.EntityItem;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.village.MerchantRecipe;
import net.minecraft.village.MerchantRecipeList;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UnifyContractTest {

    private static final ResourceLocation ID = new ResourceLocation("test:metal");

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static Unification build(String options, ItemStack... stacks) {
        var entry = LabelEntry.builder(Labels.ITEM);
        for (ItemStack stack : stacks) {
            entry.add(stack);
        }
        var labels = StrataFixture.bake(Labels.ITEM.vein(), List.of(new Deposit<>(ID, Stratum.code("test", false),
                        entry.build())));
        return Unification.of(labels,
                UnifyRules.read(JsonParser.parseString("{\"labels\":[\"test:metal\"]" + options + "}")
                                .getAsJsonObject()));
    }

    @ParameterizedTest
    @ValueSource(ints = { 0, 32766 })
    void exactAndIgnoredVariantsPrecedeWildcard(int meta) {
        ItemStack input = new ItemStack(Items.DYE, 13, meta);
        ItemStack first = new ItemStack(Items.IRON_INGOT);
        ItemStack wild = new ItemStack(Items.DYE, 1, Labels.WILDCARD);
        var exact = build("", first, input);
        assertThat(exact.of(input)).isSameAs(exact.label(ID));
        assertThat(exact.of(new ItemStack(Items.DYE, 1, meta + 1))).isNull();
        var masked = build(",\"ignore\":[\"minecraft:dye:" + meta + "\"]", first, wild, input);
        assertThat(masked.of(input)).isNull();
        assertThat(masked.main(input)).isSameAs(input);
        assertThat(masked.main(new ItemStack(Items.DYE, 1, meta + 1)).getItem()).isSameAs(Items.IRON_INGOT);
        ItemStack result = exact.main(input);
        assertThat(result.getCount()).isEqualTo(13);
        assertThat(result).isNotSameAs(first);
        assertThat(exact.main(result)).isSameAs(result);
        input.setTagCompound(new NBTTagCompound());
        assertThat(exact.main(input)).isSameAs(input);
    }

    @Test
    void parallelReadersAgreeWithMembershipAndNeverShareReplacementStacks() throws Exception {
        var members = new ArrayList<ItemStack>();
        members.add(new ItemStack(Items.IRON_INGOT));
        for (int i = 0; i < 4096; i += 3) {
            members.add(new ItemStack(Items.DYE, 1, i));
        }
        var engine = build("", members.toArray(ItemStack[]::new));
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<Integer>> readers = new ArrayList<>();
            for (int seed = 0; seed < 16; seed++) {
                Random random = new Random(seed);
                readers.add(() -> {
                    int errors = 0;
                    for (int i = 0; i < 4096; i++) {
                        int meta = random.nextInt(4096);
                        ItemStack probe = new ItemStack(Items.DYE, 4, meta);
                        ItemStack out = engine.main(probe);
                        if (meta % 3 == 0) {
                            if (out.getItem() != Items.IRON_INGOT || out.getCount() != 4 || out == engine.main(probe)) {
                                errors++;
                            }
                        } else if (out != probe) {
                            errors++;
                        }
                    }
                    return errors;
                });
            }
            for (var result : pool.invokeAll(readers)) {
                assertThat(result.get()).isZero();
            }
        }
    }

    @Test
    void explicitMainWinsAndTheKeptOwnerRetainsMetadataOrder() {
        ItemStack gold = new ItemStack(Items.GOLD_INGOT);
        var engine = build(",\"main\":{\"test:metal\":\"minecraft:gold_ingot:0\"},"
                        + "\"keep_one\":{\"all\":true,\"owners\":[\"minecraft\"]}",
                gold);
        Obj2ObjOrderedMap<String, ItemStack> input = Obj2ObjMap.linked();
        for (int meta : new int[] { 5, 3, 2, 1 }) {
            input.put("minecraft:dye:" + meta, new ItemStack(Items.DYE, 1, meta));
        }
        input.put(Labels.ITEM.name(gold), gold);
        var sorted = Unification.arranger(engine.rules(), Set.of(ID)).apply(ID, input);
        assertThat(sorted.keyStream()).containsExactly(Labels.ITEM.name(gold), "minecraft:dye:1", "minecraft:dye:2",
                "minecraft:dye:3", "minecraft:dye:5");
    }

    @Test
    void mutableOutputsAndOriginalsSurviveRepeatedPasses() {
        var machine = new Machine();
        ItemStack original = machine.output;
        var engine = build("", new ItemStack(Items.IRON_INGOT), original);
        var snapshot = new OriginalSnapshot();
        for (int i = 0; i < 100; i++) {
            var pass = new MachineRecipes(i % 2 == 0 ? engine : null, snapshot, false);
            pass.outputs(machine, "output", "extra", "optional", "absent");
            pass.keys(machine, "chances");
            snapshot.settle();
            if (i % 2 == 0) {
                assertThat(machine.output.getItem()).isSameAs(Items.IRON_INGOT);
                assertThat(machine.optional.orElseThrow().getItem()).isSameAs(Items.IRON_INGOT);
            } else {
                assertThat(machine.output).isSameAs(original);
                assertThat(machine.extra).containsExactly(original);
                assertThat(machine.chances).containsOnlyKeys(original);
                assertThat(snapshot.isEmpty()).isTrue();
            }
        }
        new MachineRecipes(engine, snapshot, false).outputs(machine, "output");
        ItemStack edited = machine.output;
        edited.grow(7);
        new MachineRecipes(null, snapshot, false).outputs(machine, "output");
        snapshot.settle();
        assertThat(machine.output).isSameAs(edited);
        assertThat(snapshot.isEmpty()).isTrue();
    }

    @Test
    void taggedOffersAndSharedRewardSourcesKeepTheirState() {
        ItemStack original = new ItemStack(Items.GOLD_INGOT, 5);
        ItemStack sold = original.copy();
        sold.setTagCompound(new NBTTagCompound());
        var engine = build("", new ItemStack(Items.IRON_INGOT), original);
        MerchantRecipeList offers = new MerchantRecipeList();
        var offer = new MerchantRecipe(original, ItemStack.EMPTY, sold, 2, 9);
        offers.add(offer);
        VillagerUnification.offers(offers, engine);
        assertThat(offer.getItemToSell()).isSameAs(sold);
        assertThat(offer.getItemToBuy().getCount()).isEqualTo(5);
        assertThat(offer.getToolUses()).isEqualTo(2);
        assertThat(offer.getMaxTradeUses()).isEqualTo(9);
        var furnace = Integrations.smelting(Map.of(new ItemStack(Items.STICK), original, new ItemStack(Items.COAL),
                        original),
                Map.of(original, 0.5F), engine);
        assertThat(furnace.outputs()).hasSize(2);
        assertThat(furnace.experience().values()).containsExactly(0.5F, 0.5F);
        assertThat(furnace.outputs().values()).allSatisfy(list -> assertThat(list).containsExactly(original));
    }

    @Test
    void dropUnificationIsOptInAndSkipsTaggedStacks() {
        ItemStack iron = new ItemStack(Items.IRON_INGOT);
        ItemStack gold = new ItemStack(Items.GOLD_INGOT, 3);
        ItemStack tagged = new ItemStack(Items.GOLD_INGOT, 2);
        tagged.setTagCompound(new NBTTagCompound());
        Unification engine = build("", iron, gold);
        assertThat(engine.label(Identifier.parse("test:metal"))).isNotNull();
        assertThat(engine.isEnabled("drops", false)).isFalse();
        assertThat(engine.isEnabled("furnace")).isTrue();
        assertThat(engine.rules().integration("drops", false)).isFalse();
        assertThat(engine.rules().recipes().ignores(Identifier.parse("minecraft:stone"))).isFalse();
        assertThat(engine.rules().recipes().removes(Identifier.parse("minecraft:stone"))).isFalse();

        List<ItemStack> blockDrops = new ArrayList<>(List.of(gold, tagged));
        Integrations.unifyHarvestDrops(blockDrops, engine);
        assertThat(blockDrops.get(0).getItem()).isSameAs(Items.IRON_INGOT);
        assertThat(blockDrops.get(0).getCount()).isEqualTo(3);
        assertThat(blockDrops.get(1)).isSameAs(tagged);

        AtomicReference<ItemStack> plainRef = new AtomicReference<>(gold.copy());
        AtomicReference<ItemStack> taggedRef = new AtomicReference<>(tagged.copy());
        EntityItem plainEntity = mock(EntityItem.class);
        when(plainEntity.getItem()).thenAnswer(_ -> plainRef.get());
        doAnswer(call -> {
            plainRef.set(call.getArgument(0));
            return null;
        }).when(plainEntity).setItem(any(ItemStack.class));
        EntityItem taggedEntity = mock(EntityItem.class);
        when(taggedEntity.getItem()).thenAnswer(_ -> taggedRef.get());
        doAnswer(call -> {
            taggedRef.set(call.getArgument(0));
            return null;
        }).when(taggedEntity).setItem(any(ItemStack.class));
        Integrations.unifyLivingDrops(List.of(plainEntity, taggedEntity), engine);
        assertThat(plainEntity.getItem().getItem()).isSameAs(Items.IRON_INGOT);
        assertThat(taggedEntity.getItem().hasTagCompound()).isTrue();
    }

    static final class Machine {

        ItemStack output = new ItemStack(Items.GOLD_INGOT, 2);
        ItemStack[] extra = { output };
        Optional<ItemStack> optional = Optional.of(output);
        Map<ItemStack, Float> chances = Map.of(output, 0.25F);

    }

}
