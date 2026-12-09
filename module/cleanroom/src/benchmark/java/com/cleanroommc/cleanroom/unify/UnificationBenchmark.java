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
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.Veins;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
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
import org.openjdk.jmh.infra.Blackhole;

import net.minecraft.init.Bootstrap;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Unification over {@code labels} labels of four elements each, from four mods with one item and 16 metas each, as
 * ore labels of a large pack look. {@code build} makes the stack lookup, {@code arrange} orders every label by owner
 * on a bake, and {@code main} maps 10,000 stacks, of which a quarter aren't unified.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class UnificationBenchmark {

    private static final String[] MODS = { "bench_c", "bench_a", "bench_d", "bench_b" };

    @Param({ "500", "2000" }) public int labels;

    private LabelIndex<ItemStack> index;
    private UnifyRules rules;
    private Unification unification;
    private BiFunction<Namespaced, Obj2ObjOrderedMap<String, ItemStack>, Obj2ObjOrderedMap<String, ItemStack>> arranger;
    private List<Namespaced> ids;
    private List<Obj2ObjOrderedMap<String, ItemStack>> elements;
    private ItemStack[] stacks;

    @Setup
    public void setUp() {
        Bootstrap.register();
        int items = (labels + 15) / 16;
        Item[][] byMod = new Item[MODS.length][items];
        for (int mod = 0; mod < MODS.length; mod++) {
            for (int i = 0; i < items; i++) {
                Item item = new Item().setHasSubtypes(true);
                ForgeRegistries.ITEMS.register(item.setRegistryName(new ResourceLocation(MODS[mod], "material_" + i)));
                byMod[mod][i] = item;
            }
        }
        List<Deposit<LabelEntry<ItemStack>>> entries = new ArrayList<>(labels);
        ids = new ArrayList<>(labels);
        elements = new ArrayList<>(labels);
        JsonArray listed = new JsonArray();
        for (int label = 0; label < labels; label++) {
            Namespaced id = new Identifier("ore", "label_" + label);
            LabelEntry.Builder<ItemStack> builder = LabelEntry.builder(Labels.ITEM);
            Obj2ObjOrderedMap<String, ItemStack> members = Obj2ObjMap.linked();
            for (Item[] mod : byMod) {
                ItemStack stack = new ItemStack(mod[label / 16], 1, label % 16);
                builder.add(stack);
                members.put(Labels.ITEM.name(stack), stack);
            }
            entries.add(new Deposit<>(id, Stratum.code("bench", false), builder.build()));
            ids.add(id);
            elements.add(members);
            listed.add(id.toString());
        }
        JsonObject json = new JsonObject();
        JsonArray owners = new JsonArray();
        owners.add("bench_a");
        owners.add("bench_b");
        json.add("owners", owners);
        json.add("labels", listed);
        rules = UnifyRules.read(json);
        index = Veins.bake(Labels.ITEM.vein(), entries);
        unification = Unification.of(index, rules);
        arranger = Unification.arranger(rules, index.labels());

        Random random = new Random(1122);
        stacks = new ItemStack[10_000];
        for (int i = 0; i < stacks.length; i++) {
            Item item = byMod[random.nextInt(MODS.length)][random.nextInt(items)];
            stacks[i] = new ItemStack(item, 1 + random.nextInt(64), random.nextInt(4) == 0 ? 16 + i % 16 : i % 16);
        }
    }

    @Benchmark
    public Unification build() {
        return Unification.of(index, rules);
    }

    @Benchmark
    public void arrange(Blackhole blackhole) {
        for (int i = 0; i < ids.size(); i++) {
            blackhole.consume(arranger.apply(ids.get(i), new Obj2ObjLinkedMap<>(elements.get(i))));
        }
    }

    @Benchmark
    public void main(Blackhole blackhole) {
        for (ItemStack stack : stacks) {
            blackhole.consume(unification.main(stack));
        }
    }

}
