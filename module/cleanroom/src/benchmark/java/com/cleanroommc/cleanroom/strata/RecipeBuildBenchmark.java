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

import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipes;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import zone.rong.imaginebreaker.Index;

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

import net.minecraft.init.Bootstrap;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.IFMLSidedHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Builds and installs {@code recipes} shaped recipes. {@code changed} has other results each time, so every recipe is
 * built again. {@code edited} changes one recipe and carries the others in new objects, as a reload does.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class RecipeBuildBenchmark {

    @Param({ "10000" }) public int recipes;

    private Recipes diamonds;
    private Recipes apples;
    private boolean flip;

    private static List<Recipe> unbuilt(Recipes recipes) {
        List<Recipe> copies = new ArrayList<>(recipes.entries().size());
        recipes.entries().forEach(recipe -> copies.add(recipe.withBuilt(null)));
        return copies;
    }

    @Setup
    public void setUp() {
        Bootstrap.register();
        new ForgeLifecycle(null, _ -> { });
        Index.get()
                .set(FMLCommonHandler.instance(), Index.get().declaredField(FMLCommonHandler.class, "sidedDelegate"),
                        Proxy.newProxyInstance(IFMLSidedHandler.class.getClassLoader(),
                                new Class<?>[] { IFMLSidedHandler.class }, (_, _, _) -> null));
        diamonds = make("diamond");
        apples = make("apple");
    }

    @Benchmark
    public void changed() {
        flip = !flip;
        VanillaRecipes.RECIPES.apply(Side.CLIENT, new Recipes(unbuilt(flip ? diamonds : apples),
                        diamonds.numericIds()));
    }

    @Benchmark
    public void edited() {
        flip = !flip;
        List<Recipe> next = unbuilt(diamonds);
        if (flip) {
            next.set(0, apples.entries().getFirst().withBuilt(null));
        }
        VanillaRecipes.RECIPES.apply(Side.CLIENT, new Recipes(next, diamonds.numericIds()));
    }

    private Recipes make(String result) {
        Stratum source = Stratum.code("bench", false);
        List<Deposit<Recipe>> files = new ArrayList<>(recipes);
        for (int i = 0; i < recipes; i++) {
            byte[] json = """
                          {"type":"minecraft:crafting_shaped","group":"bench%d","pattern":["###","#X#","###"],
                           "key":{"#":{"item":"minecraft:stick"},"X":[{"item":"minecraft:iron_ingot"},{"item":"minecraft:gold_ingot"}]},
                           "result":{"item":"minecraft:%s","count":%d}}""".formatted(i, result,
                    1 + i % 64).getBytes(StandardCharsets.UTF_8);
            ResourceLocation name = new ResourceLocation("bench", "recipe_" + i);
            files.add(new Deposit<>(name, source, new Recipe(name, json, null, null)));
        }
        return VanillaRecipes.RECIPES.finish(files);
    }

}
