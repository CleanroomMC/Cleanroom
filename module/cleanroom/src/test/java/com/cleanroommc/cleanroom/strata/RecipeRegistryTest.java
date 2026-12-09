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
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.IConditionFactory;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.RegistryManager;

import java.util.AbstractCollection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static com.cleanroommc.cleanroom.strata.StrataFixture.recipes;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Rebuilds of the recipe registry, and what {@code ForgeRegistry.replaceAll} promises them.
 */
// Installs a ForgeLifecycle and rewrites the recipe registry
@ForgeTestRunner.Isolated
class RecipeRegistryTest {

    private static final ImagineBreaker BREAKER = Index.get();
    private static final ResourceLocation A = id("a");
    private static final ResourceLocation B = id("b");
    private static final ResourceLocation C = id("c");
    private static final Stratum MOD = Stratum.mod("tweaks", Set.of("tweaks"), null, false, Set.of());
    private static final Stratum PACK = Stratum.pack(Stratum.Band.STRATA_PACKS, "tweaks", null, false, 0);
    private static final Stratum LEGACY = Stratum.pack(Stratum.Band.STRATA_PACKS, "old", null, true, 0);

    private static ForgeRegistry<IRecipe> registry;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
        new ForgeLifecycle(null, _ -> { });
        // No server runs, so the rebuild carries no recipe books
        StrataFixture.sidedHandler((_, _, _) -> null);
        registry = RegistryManager.ACTIVE.getRegistry(GameData.RECIPES);
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("tweaks", path);
    }

    private static Recipes finish(List<Deposit<Recipe>> files) {
        return VanillaRecipes.RECIPES.finish(files);
    }

    private static Recipes finish(String result, ResourceLocation... names) {
        return finish(files(MOD, result, names));
    }

    private static List<Deposit<Recipe>> files(Stratum source, String result, ResourceLocation... names) {
        byte[] json = JsonDialect.writeBytes(JsonParser.parseString("""
                                                                    {"type": "minecraft:crafting_shapeless", "ingredients": [{"item": "minecraft:stick"}],
                                                                     "result": {"item": "minecraft:%s"}}""".formatted(result)));
        return List.of(names)
                .stream()
                .map(name -> new Deposit<>(name, source, new Recipe(name, json, null, null)))
                .toList();
    }

    private static IRecipe code(ResourceLocation name) {
        return new ShapelessRecipes("", new ItemStack(Items.STICK), NonNullList.create()).setRegistryName(name);
    }

    private static Item output(ResourceLocation name) {
        return registry.getValue(name).getRecipeOutput().getItem();
    }

    /**
     * What a mod does to an open registry.
     */
    private static void edit(Runnable edit) {
        boolean locked = registry.isLocked();
        registry.unfreeze();
        try {
            edit.run();
        } finally {
            if (locked) {
                registry.freeze();
            }
        }
    }

    private static RegistryManager snapshot() {
        RegistryManager snapshot = new RegistryManager("test");
        ForgeRegistry<IRecipe> frozen = snapshot.getRegistry(GameData.RECIPES, RegistryManager.ACTIVE);
        frozen.replaceAll(List.copyOf(registry.getValuesCollection()), registry::getID);
        return snapshot;
    }

    @BeforeEach
    void start() {
        recipes(List.of());
    }

    @AfterEach
    void end() {
        edit(() -> registry.replaceAll(List.of(), null));
        VanillaRecipes.RECIPES.reset(Side.CLIENT);
        RegistryManager.FROZEN.clean();
    }

    @Test
    void aRebuildInstallsOnlyWhatChangedAndViewsFollowIt() {
        Collection<IRecipe> values = registry.getValuesCollection();
        Set<ResourceLocation> keys = registry.getKeys();
        Recipes first = finish("diamond", A);
        IRecipe installed = registry.getValue(A);
        assertThat(first.numericIds().get(A)).isEqualTo(registry.getID(A));
        assertThat(output(A)).isSameAs(Items.DIAMOND);
        assertThat(keys).contains(A);
        assertThat(values).contains(installed);

        finish("diamond", A);
        assertThat(registry.getValue(A)).isSameAs(installed);

        finish("emerald", A);
        assertThat(output(A)).isSameAs(Items.EMERALD);
        assertThat(values).doesNotContain(installed).contains(registry.getValue(A));

        finish(List.of());
        assertThat(keys).doesNotContain(A);
    }

    @Test
    void aRemovedRecipesNumberStaysReserved() {
        Recipes first = finish("diamond", A, B);
        int a = first.numericIds().get(A);
        int b = first.numericIds().get(B);
        Recipes removed = finish("emerald", B, C);
        assertThat(removed.numericIds().get(B)).isEqualTo(b);
        assertThat(registry.getValue(a)).isNull();
        assertThat(finish("emerald", C, B, A).numericIds().get(A)).isEqualTo(a);
    }

    @Test
    void aClientTakesTheServersNumbersUntilItReverts() {
        Recipes local = finish("diamond", A);
        int own = local.numericIds().get(A);
        RegistryManager before = snapshot();
        Obj2IntMap<Namespaced> remote = Obj2IntMap.create();
        remote.putAll(local.numericIds());
        remote.put(A, own + 10_000);
        VanillaRecipes.RECIPES.apply(Side.CLIENT, new Recipes(local.entries(), remote));
        assertThat(registry.getID(A)).isEqualTo(own + 10_000);
        assertThat(registry.getValue(own)).isNull();
        GameData.revert(before, GameData.RECIPES, false);
        assertThat(registry.getID(A)).isEqualTo(own);
    }

    @Test
    void codeChangesBeforeSettlingSurviveWorldChangesAndReverts() {
        IRecipe added = code(id("added"));
        finish("diamond", A, B);
        edit(() -> {
            registry.register(added);
            registry.remove(B);
        });
        VanillaRecipes.settle();
        IRecipe settled = registry.getValue(A);
        RegistryManager frozen = snapshot();

        finish("emerald", A, B);
        assertThat(output(A)).isSameAs(Items.EMERALD);
        assertThat(registry.getValue(id("added"))).isSameAs(added);
        assertThat(registry.containsKey(B)).isFalse();

        GameData.revert(frozen, GameData.RECIPES, false);
        VanillaRecipes.reverted();
        finish("diamond", A, B);
        assertThat(registry.getValue(A)).isSameAs(settled);
        assertThat(registry.getValue(id("added"))).isSameAs(added);
        assertThat(registry.containsKey(B)).isFalse();

        // The revert itself is no code edit, so a later change to the file still shows
        finish("emerald", A, B);
        assertThat(output(A)).isSameAs(Items.EMERALD);
    }

    /**
     * Mods change recipes they don't own in place, in postinit.
     */
    @Test
    void removingAPackRestoresTheModsRecipe() {
        finish("diamond", A);
        IRecipe settled = registry.getValue(A);
        settled.getRecipeOutput().setCount(7);
        VanillaRecipes.settle();
        List<Deposit<Recipe>> covered = new ArrayList<>(files(MOD, "diamond", A));
        covered.addAll(files(PACK, "emerald", A));
        finish(covered);
        assertThat(output(A)).isSameAs(Items.EMERALD);
        finish("diamond", A);
        assertThat(registry.getValue(A)).isSameAs(settled);
    }

    /**
     * Forge read a file's conditions with its {@code _constants.json} before it looked at {@code remove}.
     */
    @Test
    void legacyConditionsSeeTheirConstantsBeforeARemovalApplies() {
        CraftingHelper.register(id("lacks_x"), (IConditionFactory) (context, _) -> () -> context.getConstant("X")
                        == null);
        byte[] constants = JsonDialect.writeBytes(JsonParser.parseString("""
                                                                         [{"name": "X", "ingredient": {"item": "minecraft:stick"}}]"""));
        byte[] removal = JsonDialect.writeBytes(JsonParser.parseString("""
                                                                       {"remove": true, "conditions": [{"type": "tweaks:lacks_x"}]}"""));
        for (byte[] given : new byte[][] { constants, null }) {
            List<Deposit<Recipe>> evaluated = VanillaRecipes.evaluate(List.of(new Deposit<>(A, LEGACY, new Recipe(A,
                                    removal, given, null))),
                    Obj2ObjMap.create(), new ArrayList<>());
            if (given != null) {
                assertThat(evaluated).isEmpty();
            } else {
                assertThat(evaluated).singleElement().satisfies(deposit -> assertThat(deposit.value()).isNull());
            }
        }
    }

    @Test
    void anotherThreadsWriteDuringAReplaceLandsAfterIt() throws InterruptedException {
        IRecipe kept = code(id("kept"));
        IRecipe racing = code(id("racing"));
        Thread writer = new Thread(() -> registry.register(racing));
        Collection<IRecipe> values = new AbstractCollection<>() {

            @Override
            public Iterator<IRecipe> iterator() {
                writer.start();
                while (writer.getState() != Thread.State.BLOCKED && writer.isAlive()) {
                    Thread.onSpinWait();
                }
                return List.of(kept).iterator();
            }

            @Override
            public int size() {
                return 1;
            }

        };
        boolean locked = registry.isLocked();
        registry.unfreeze();
        registry.replaceAll(values, null);
        writer.join();
        if (locked) {
            registry.freeze();
        }
        assertThat(registry.getValuesCollection()).containsExactly(kept, racing);
    }

    @Test
    void iteratingGivesIdOrderAndMissesWhatIsRemovedMeanwhile() {
        edit(() -> registry.registerAll(code(A), code(B), code(C)));
        // Other tests may have reserved ids for these names
        List<ResourceLocation> order = Stream.of(A, B, C).sorted(Comparator.comparingInt(registry::getID)).toList();
        // The later passes read values kept from an earlier one
        for (int i = 0; i < 3; i++) {
            assertThat(registry).extracting(IRecipe::getRegistryName).containsExactlyElementsOf(order);
        }
        Iterator<IRecipe> recipes = registry.iterator();
        assertThat(recipes.next().getRegistryName()).isEqualTo(order.get(0));
        edit(() -> registry.remove(order.get(2)));
        assertThat(recipes.next().getRegistryName()).isEqualTo(order.get(1));
        assertThat(recipes.hasNext()).isFalse();
        assertThat(registry).extracting(IRecipe::getRegistryName).containsExactlyElementsOf(order.subList(0, 2));
    }

    @Test
    void aRemoteClientBindsBuiltRecipesAfterApplying() {
        ResourceLocation remoteId = id("remote");
        byte[] json = JsonDialect.writeBytes(
                JsonParser.parseString("{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[{\"item\":\"minecraft:stick\"}],"
                                + "\"result\":{\"item\":\"minecraft:diamond\"}}"));
        Obj2IntMap<Namespaced> numbers = Obj2IntMap.create();
        numbers.put(remoteId, 9999);
        Recipes remote = new Recipes(List.of(new Recipe(remoteId, json, null, null)), numbers);
        assertThat(remote.all()).isEmpty();
        RegistryManager before = snapshot();
        try {
            VanillaRecipes.RECIPES.apply(Side.CLIENT, remote);
            assertThat(remote.all()).hasSize(1);
            assertThat(remote.get(remoteId)).isSameAs(registry.getValue(remoteId)).isNotNull();
            assertThat(remote.numericId(remoteId)).isEqualTo(9999);
        } finally {
            GameData.revert(before, GameData.RECIPES, false);
        }
    }

}
