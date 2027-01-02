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
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.NonNullList;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.FMLContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.RegistryManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots a small game jar's recipes, edits them as mods do in preinit, then runs Forge's first load over them.
 */
// Extends the class path and fills the recipe and Strata registries
@ForgeTestRunner.Isolated
class VanillaRecipesLoadTest {

    private static final ResourceLocation BOWL = new ResourceLocation("bowl");
    private static final ResourceLocation CHEST = new ResourceLocation("chest");
    private static final ResourceLocation LADDER = new ResourceLocation("ladder");
    private static final ResourceLocation TRAPDOOR = new ResourceLocation("trapdoor");
    private static final ResourceLocation ADDED = new ResourceLocation("added");
    private static final ResourceLocation FILE = new ResourceLocation("a_file");
    // The game registers this one and the shield from code
    private static final ResourceLocation FIREWORKS = new ResourceLocation("fireworks");
    private static final ResourceLocation SHIELD = new ResourceLocation("shielddecoration");
    private static final ResourceLocation EARLY = new ResourceLocation("tweaks", "early");
    private static final ResourceLocation FILLER = new ResourceLocation("tweaks", "filler");
    private static final ResourceLocation LATE = new ResourceLocation("tweaks", "a_late_one");

    @TempDir static Path dir;

    private static ForgeRegistry<IRecipe> registry;
    private static IRecipe bowl;
    private static IRecipe chest;
    private static IRecipe trapdoor;
    private static List<ResourceLocation> startup;

    @BeforeAll
    static void load() throws IOException {
        Path game = zip(dir.resolve("game.jar"), Map.of("assets/.mcassetsroot", "",
                        "assets/minecraft/recipes/bowl.json", shapeless("planks", "bowl"),
                        "assets/minecraft/recipes/chest.json", shapeless("planks", "chest"),
                        "assets/minecraft/recipes/ladder.json", shapeless("planks", "ladder"),
                        "assets/minecraft/recipes/trapdoor.json", shapeless("planks", "trapdoor")));
        ImagineBreaker breaker = Index.get();
        ClassLoader loader = CraftingManager.class.getClassLoader();
        assertThat(loader.getResource("assets/.mcassetsroot")).isNull();
        breaker.invoke(loader, breaker.declaredMethod(loader.getClass(), "appendToClassPathForInstrumentation",
                        String.class),
                game.toString());
        Launch.minecraftHome = dir.toFile();
        Bootstrap.register();
        StrataFixture.sidedHandler((_, method, _) -> method.getName().equals("getSide") ? Side.SERVER : null);
        new ForgeLifecycle(null, _ -> { });
        OreDictionary.getOreNames();
        registry = (ForgeRegistry<IRecipe>) ForgeRegistries.RECIPES;
        bowl = registry.getValue(BOWL);
        chest = registry.getValue(CHEST);
        trapdoor = code(TRAPDOOR);

        ModMetadata tweaks = new ModMetadata();
        tweaks.modId = "tweaks";
        ForgeLifecycle.current().setActive(new DummyModContainer(tweaks));
        registry.remove(LADDER);
        registry.register(trapdoor);
        registry.register(code(EARLY));
        ForgeLifecycle.current().setActive(null);

        pack("bowl", shapeless("log", "bowl"));
        pack("a_file", shapeless("log", "ladder"));
        StrataLifecycle.setup();
        VanillaRecipes.load();
        // What listeners of the recipe registry event do
        // A recipe registered again moves to the end
        ForgeLifecycle.current().setActive(new DummyModContainer(tweaks));
        registry.remove(SHIELD);
        for (ResourceLocation id : List.of(FILLER, SHIELD, LATE)) {
            registry.register(code(id));
        }
        ForgeLifecycle.current().setActive(null);
        startup = order();
        VanillaRecipes.settle();
        GameData.freezeData();
    }

    private static String shapeless(String ingredient, String result) {
        return """
               {"type": "crafting_shapeless", "ingredients": [{"item": "minecraft:%s", "data": 0}],
                "result": {"item": "minecraft:%s"}}""".formatted(ingredient, result);
    }

    private static IRecipe code(ResourceLocation name) {
        return new ShapelessRecipes("", new ItemStack(Items.STICK), NonNullList.create()).setRegistryName(name);
    }

    private static List<ResourceLocation> order() {
        return registry.getValuesCollection().stream().map(IRecipe::getRegistryName).toList();
    }

    private static void reload() {
        var recipes = VanillaRecipes.RECIPES;
        recipes.finish(StrataSystem.pipeline().prepareNow(List.of(recipes)).get(recipes));
    }

    private static Path pack(String name, String recipe) throws IOException {
        String path = "strata/tweaks/data/minecraft/recipes/" + name + ".json";
        return folder(dir, Map.of(path, recipe)).resolve(path);
    }

    private static void assertModsEditsHold() {
        assertThat(CraftingManager.getRecipe(LADDER)).isNull();
        assertThat(CraftingManager.getRecipe(TRAPDOOR)).isSameAs(trapdoor);
        assertThat(CraftingManager.getRecipe(EARLY)).isNotNull();
    }

    @Test
    void theFirstLoadKeepsWhatTheGameBuiltAndWhatModsDid() {
        assertThat(CraftingManager.getRecipe(CHEST)).isNotNull().isSameAs(chest);
        assertThat(chest.getIngredients()).singleElement().isInstanceOf(OreIngredient.class);
        assertThat(CraftingManager.getRecipe(FIREWORKS)).isNotNull();
        assertThat(CraftingManager.getRecipe(BOWL)).isNotNull().isNotSameAs(bowl);
        assertModsEditsHold();
        reload();
        assertModsEditsHold();
    }

    /**
     * Mods that look for a match themselves walk the registry's values. The game walks the numbers.
     */
    @Test
    void theGamesRecipesComeFirstThenEarlyCodeThenFilesThenLateCode() throws IOException {
        assertThat(startup.subList(0, startup.indexOf(EARLY))).contains(BOWL, CHEST, FIREWORKS);
        assertThat(startup.subList(startup.indexOf(EARLY), startup.size())).containsExactly(EARLY, FILE, FILLER, SHIELD,
                LATE);
        List<ResourceLocation> numbered = new ArrayList<>();
        CraftingManager.REGISTRY.forEach(recipe -> numbered.add(recipe.getRegistryName()));
        assertThat(numbered).containsSubsequence(CHEST, EARLY, FILE, FILLER, LATE);
        assertThat(order()).isEqualTo(startup);

        // A file that appears later joins the files, and goes without a trace
        Path file = pack("added", shapeless("log", "chest"));
        reload();
        List<ResourceLocation> grown = new ArrayList<>(startup);
        grown.add(grown.indexOf(LATE), ADDED);
        assertThat(order()).isEqualTo(grown);
        Files.delete(file);
        reload();
        assertThat(order()).isEqualTo(startup);
    }

    /**
     * Mods call Forge's loader again, some to read the frozen registry.
     */
    @ParameterizedTest
    @CsvSource({ "false,false", "true," })
    void theGamesRecipeComesBackOnceAPackLetsGoOfIt(boolean removes, @Nullable Boolean loadAgain) throws IOException {
        Path file = pack("chest", removes ? "{\"remove\": true}" : shapeless("log", "chest"));
        reload();
        assertThat(CraftingManager.getRecipe(CHEST)).isNotSameAs(chest).matches(recipe -> removes == (recipe == null));
        if (loadAgain != null) {
            CraftingHelper.loadRecipes(loadAgain);
            assertModsEditsHold();
        }
        Files.delete(file);
        reload();
        assertThat(CraftingManager.getRecipe(CHEST)).isSameAs(chest);
        assertThat(VanillaRecipes.outside(CHEST)).isEmpty();
    }

    @Test
    void aSaveThatListsRecipesOpensWithTheOnesInstalled() {
        ForgeRegistry.Snapshot recipes = registry.makeSnapshot();
        // Two names on one id, which ForgeRegistry.sync refuses
        recipes.ids.put(new ResourceLocation("gone", "recipe"), recipes.ids.get(CHEST));
        NBTTagCompound registries = new NBTTagCompound();
        RegistryManager.ACTIVE
                .takeSnapshot(true)
                .forEach((name, saved) -> registries.setTag(name.toString(), saved.write()));
        registries.setTag(GameData.RECIPES.toString(), recipes.write());
        NBTTagCompound tag = new NBTTagCompound();
        tag.setTag("Registries", registries);
        List<ResourceLocation> before = order();
        // Answers the prompt a missing entry brings up
        System.setProperty("fml.queryResult", "confirm");
        new FMLContainer().readData(null, null, Map.of(), tag);
        assertThat(order()).isEqualTo(before);
    }

    /**
     * The server installs the world's packs before it loads the ids the world was saved with.
     */
    @Test
    void openingAWorldKeepsTheRecipesOfItsPacks() throws IOException {
        Path file = pack("added", shapeless("log", "chest"));
        reload();
        IRecipe added = CraftingManager.getRecipe(ADDED);
        assertThat(added).isNotNull();
        Map<ResourceLocation, ForgeRegistry.Snapshot> saved = RegistryManager.ACTIVE.takeSnapshot(true);
        saved.get(GameData.ITEMS).ids.put(Items.STICK.getRegistryName(), 20_000);
        GameData.injectSnapshot(saved, true, true);
        assertThat(Item.getIdFromItem(Items.STICK)).isEqualTo(20_000);
        assertThat(CraftingManager.getRecipe(ADDED)).isSameAs(added);

        Files.delete(file);
        GameData.revertToFrozen();
        // The id mapping event does this in the game
        VanillaRecipes.reverted();
        assertThat(CraftingManager.getRecipe(ADDED)).isNull();
    }

}
