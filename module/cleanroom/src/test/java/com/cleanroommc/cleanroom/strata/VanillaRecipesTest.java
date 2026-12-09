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

import com.cleanroommc.cleanroom.strata.VanillaRecipes.Recipe;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.minecraft.init.Bootstrap;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.util.ResourceLocation;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.cleanroommc.cleanroom.strata.StrataFixture.recipes;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * How recipes from files, code and packs layer, without the registry.
 */
class VanillaRecipesTest {

    private static final ResourceLocation A = new ResourceLocation("mymod", "a");
    private static final ResourceLocation B = new ResourceLocation("mymod", "b");
    private static final ResourceLocation C = new ResourceLocation("mymod", "c");
    private static final ResourceLocation D = new ResourceLocation("mymod", "d");
    private static final Stratum MOD = Stratum.mod("mymod", Set.of("mymod"), null, false, Set.of());
    private static final Stratum PACK = Stratum.pack(Stratum.Band.STRATA_PACKS, "tweaks", null, false, 0);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static Recipe code(ResourceLocation id) {
        return Recipe.code(id, new VanillaRecipes.Placeholder().setRegistryName(id));
    }

    private static JsonObject json(String result) {
        JsonObject json = new JsonObject();
        json.addProperty("result", result);
        return json;
    }

    private static Deposit<Recipe> file(ResourceLocation id, Stratum source, String result) {
        return new Deposit<>(id, source, new Recipe(id, JsonDialect.writeBytes(json(result)), null, null));
    }

    @SafeVarargs
    private static List<Recipe> winners(Deposit<Recipe>... files) {
        return VanillaRecipes.merge(List.of(files)).values().stream().map(all -> all.getLast().value()).toList();
    }

    private static byte[] wire(List<Recipe> entries, int... numbers) {
        Obj2IntMap<Namespaced> ids = Obj2IntMap.create();
        for (int i = 0; i < numbers.length; i++) {
            ids.put(entries.get(i).id(), numbers[i]);
        }
        return new BytesWriter().write(new VanillaRecipes.Recipes(entries, ids), RecipeSync::write).toArray();
    }

    @Test
    void whatCodeChangedOutranksModsButNotPacks() {
        IRecipe fileB = code(B).built();
        IRecipe fileC = code(C).built();
        recipes(List.of(code(A), new Recipe(B, JsonDialect.writeBytes(json("b")), null, fileB), new Recipe(C,
                        JsonDialect.writeBytes(json("c")), null, fileC)));
        IRecipe replacedB = code(B).built();
        Map<Namespaced, IRecipe> registry = new LinkedHashMap<>();
        registry.put(B, replacedB);
        registry.put(D, code(D).built());
        // A and C went, B was replaced, D is new
        assertThat(VanillaRecipes.capture(registry)).isEqualTo(4);

        List<Recipe> merged = winners(file(B, MOD, "b"), file(C, MOD, "c"), file(D, MOD, "d"));
        assertThat(merged).extracting(Recipe::id).containsExactly(B, D);
        assertThat(merged.get(0).built()).isSameAs(replacedB);
        assertThat(merged.get(1).parseJson()).isEqualTo(json("d"));

        merged = winners(file(B, MOD, "b"), file(C, MOD, "c"), file(C, PACK, "pack"));
        assertThat(merged).extracting(Recipe::id).containsExactly(B, C, D);
        assertThat(merged.get(1).parseJson()).isEqualTo(json("pack"));
    }

    /**
     * A mod's own ingredient or recipe type runs its code, and buckets run the item's.
     */
    @ParameterizedTest
    @CsvSource(delimiter = '|',
            value = {
                    "minecraft | minecraft:crafting_shapeless','ingredients':[{'item':'stick'}],'result':{'item':'minecraft:apple'}} | true",
                    "minecraft | minecraft:crafting_shapeless','ingredients':[{'item':'bucket'}],'result':{'item':'minecraft:apple'}} | false",
                    "mymod | minecraft:crafting_shapeless','ingredients':[{'item':'bucket'}],'result':{'item':'minecraft:apple'}} | true",
                    "mymod | minecraft:crafting_shaped','pattern':['a'],'key':{'a':[{'item':'minecraft:lava_bucket'}]},'result':{'item':'minecraft:apple'}} | false",
                    "mymod | minecraft:crafting_shaped','pattern':['a'],'key':{'a':{'item':'#ANY'}},'result':{'item':'minecraft:milk_bucket'}} | false",
                    "mymod | mymod:custom','ingredients':[],'result':{'item':'minecraft:apple'}} | false",
            })
    void onlyRecipesThatRunNoModCodeParseOnThePool(String namespace, String json, boolean pooled) {
        assertThat(VanillaRecipes.forgeFactories(JsonParser.parseString(("{'type':'" + json).replace('\'', '"')),
                namespace)).isEqualTo(pooled);
    }

    @Test
    void syncedRecipesKeepOrderNumbersAndSharedConstants() {
        byte[] constants = "[{\"name\":\"X\",\"n\":1}]".getBytes(StandardCharsets.UTF_8);
        byte[] other = "[{\"name\":\"X\",\"n\":1.0}]".getBytes(StandardCharsets.UTF_8);
        byte[] json = JsonDialect.writeBytes(json("a"));
        ResourceLocation d = new ResourceLocation("other", "d");
        byte[] encoded = wire(List.of(Recipe.code(B, null), new Recipe(A, json, constants, null), new Recipe(C, json,
                                constants.clone(), null),
                        new Recipe(d, json, other, null)),
                28, 15, 5, 6);
        VanillaRecipes.Recipes received = new BytesReader(encoded).read(RecipeSync::read);
        assertThat(received.entries()).extracting(Recipe::id).containsExactly(B, A, C, d);
        assertThat(received.entries())
                .extracting(entry -> received.numericId(entry.id()))
                .containsExactly(28, 15, 5, 6);
        assertThat(received.entries().getFirst().jsonBytes()).isNull();
        assertThat(received.entries().get(1).jsonBytes()).isEqualTo(json);
        assertThat(received.entries().get(1).constantsBytes())
                .isEqualTo(constants)
                .isSameAs(received.entries().get(2).constantsBytes());
        assertThat(received.entries().getLast().constantsBytes()).isEqualTo(other);
    }

}
