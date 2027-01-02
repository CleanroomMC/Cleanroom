/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility.unify;

import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.unify.Integrations;
import com.cleanroommc.cleanroom.unify.MachineRecipes;
import com.cleanroommc.cleanroom.unify.Unification.Unified;
import com.cleanroommc.cleanroom.unify.UnifyRules;
import com.cleanroommc.cleanroom.unify.VillagerUnification;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.chars.Char2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.ints.IntSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.common.collect.Multimap;
import org.jspecify.annotations.Nullable;

import net.minecraft.block.Block;
import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.item.crafting.Ingredient;
import net.minecraft.item.crafting.ShapedRecipes;
import net.minecraft.item.crafting.ShapelessRecipes;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.oredict.OreDictionary;
import net.minecraftforge.oredict.OreIngredient;
import net.minecraftforge.oredict.ShapedOreRecipe;
import net.minecraftforge.oredict.ShapelessOreRecipe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static com.cleanroommc.cleanroom.unify.MachineRecipes.call;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.callDeclared;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.construct;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.field;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.get;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.present;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.rehash;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.set;
import static com.cleanroommc.cleanroom.unify.MachineRecipes.type;

/**
 * Every third-party mod integration and reference owned by unification: machine recipe rewrites, mod config
 * preferences, villager trade handlers, legacy crafting recipe adapters, CraftTweaker scripts and JEI/HEI hooks.
 */
public final class ModUnification {

    private static final String IC2 = "ic2.core.recipe.";
    private static final String CLASSIC = "ic2.core.item.recipe.";
    private static final String CLASSIC_RECIPES = "ic2.api.classic.recipe.ClassicRecipes";
    private static final String IE_VILLAGER = "blusunrize.immersiveengineering.common.util.IEVillagerHandler$";
    private static final Class<?>[] NO_TYPES = {};
    private static final String[] MEK_UNIDICT = {
            "ENERGIZED_SMELTER", "ENRICHMENT_CHAMBER", "CRUSHER", "COMBINER", "CHEMICAL_INJECTION_CHAMBER",
            "METALLURGIC_INFUSER", "PRECISION_SAWMILL", "CHEMICAL_CRYSTALLIZER", "PRESSURIZED_REACTION_CHAMBER"
    };
    private static final String[] MEK_OUT = { "output", "primaryOutput", "secondaryOutput", "itemOutput" };
    private static final String[] MEK_IN = { "ingredient", "itemStack", "inputStack" };
    private static final String[] IC2_MACHINES = {
            "centrifuge", "compressor", "blastfurnace", "macerator", "metalformerCutting", "metalformerExtruding",
            "metalformerRolling", "blockcutter", "extractor", "oreWashing"
    };
    private static final String[] TR_MACHINES = {
            "alloySmelter", "assemblingMachine", "centrifuge", "chemicalReactor", "compressor", "extractor", "grinder",
            "plateBendingMachine", "recycler", "solidCanningMachine", "wireMill"
    };
    private static final String[] TE_COMPACTOR = { "recipeMapAll", "recipeMapPlate", "recipeMapCoin", "recipeMapGear" };
    private static final Map<String, Boolean> SHAPED = Map.ofEntries(Map.entry(ShapedRecipes.class.getName(), true),
            Map.entry(ShapelessRecipes.class.getName(), false), Map.entry(ShapedOreRecipe.class.getName(), true),
            Map.entry(ShapelessOreRecipe.class.getName(), false), Map.entry(
                    "mods.railcraft.common.util.crafting.ShapedRailcraftRecipe", true),
            Map.entry("mods.railcraft.common.util.crafting.ShapelessRailcraftRecipe", false), Map.entry(
                    "shadows.placebo.util.FastShapelessRecipe", false),
            Map.entry("forestry.core.recipes.ShapedRecipeCustom", true), Map.entry(
                    "mekanism.common.recipe.ShapedMekanismRecipe", true),
            Map.entry("mekanism.common.recipe.ShapelessMekanismRecipe", false), Map.entry(IC2 + "AdvRecipe", true),
            Map.entry(IC2 + "AdvShapelessRecipe", false), Map.entry(CLASSIC + "AdvRecipe", true), Map.entry(CLASSIC
                            + "AdvShapelessRecipe",
                    false));

    static List<Mod> all = List.of(mod("abyssal_craft", "abyssalcraft", ModUnification::abyssalCraft), mod(
                    "actually_additions", "actuallyadditions", (m, _) -> {
                        String api = "de.ellpeck.actuallyadditions.api.ActuallyAdditionsAPI";
                        m.table(api, "CRUSHER_RECIPES", "outputOne", "outputTwo");
                        m.table(api, "EMPOWERER_RECIPES", "output");
                        m.table(api, "RECONSTRUCTOR_LENS_CONVERSION_RECIPES", "output");
                    }),
            mod("advanced_rocketry", "advancedrocketry", ModUnification::advancedRocketry), mod("advanced_solar_panels",
                    "advanced_solar_panels", (m, _) -> {
                        Class<?> manager = type("com.chocohead.advsolar.IMolecularTransformerRecipeManager");
                        m.each(call(get(manager, "RECIPES"), "getRecipes"), "output");
                    }),
            mod("applied_energistics_2", "appliedenergistics2", ModUnification::appliedEnergistics2), mod(
                    "astral_sorcery", "astralsorcery", ModUnification::astralSorcery),
            mod("base_metals", "basemetals", ModUnification::baseMetals), mod("blood_magic", "bloodmagic",
                    ModUnification::bloodMagic),
            mod("chickens", "chickens", ModUnification::chickens), mod("embers", "embers", (m, _) -> m.table(
                            "teamroots.embers.recipe.RecipeRegistry", "stampingRecipes", "result")),
            mod("ender_io", "enderio", ModUnification::enderIO), mod("forestry", "forestry", ModUnification::forestry),
            mod("forge_craft", "forgecraft", (m, _) -> {
                String p = "nmd.primal.forgecraft.crafting.";
                m.table(p + "AnvilCrafting", "anvilRecipes", "output");
                m.table(p + "CastingCrafting", "castingRecipes", "output");
                m.table(p + "ForgeCrafting", "forgeRecipes", "output");
            }),
            mod("gadgetry_core", "gadgetrycore", (m, _) -> m.table("epicsquid.gadgetry.core.recipe.AlloyRecipe",
                            "recipes", "output")),
            mod("gadgetry_machines", "gadgetrymachines", (m, _) -> m.table(
                            "epicsquid.gadgetry.machines.recipe.GrindingRecipe", "recipes", "output")),
            mod("immersive_engineering", "immersiveengineering", ModUnification::immersiveEngineering), mod(
                    "industrial_craft_2", "ic2", ModUnification::industrialCraft2),
            new Mod("industrial_craft_2_classic", ModUnification::classicLoaded,
                    ModUnification::industrialCraft2Classic),
            mod("industrial_foregoing", "industrialforegoing", (m, _) -> {
                String p = "com.buuz135.industrial.api.recipe.";
                for (Object entries : (Object[]) get(type(p + "LaserDrillEntry"), "LASER_DRILL_ENTRIES")) {
                    m.each(entries, "stack");
                }
                m.table(p + "ore.OreFluidEntrySieve", "ORE_FLUID_SIEVE", "output");
            }),
            mod("magneticraft", "magneticraft", ModUnification::magneticraft), mod("mekanism", "mekanism",
                    ModUnification::mekanism),
            mod("railcraft", "railcraft", ModUnification::railcraft), mod("tech_reborn", "techreborn",
                    ModUnification::techReborn),
            mod("thermal_expansion", "thermalexpansion", ModUnification::thermalExpansion), mod("draconic_evolution",
                    "draconicevolution", ModUnification::draconicEvolution));

    static final List<String> MACHINE_IDS = all.stream().map(Mod::id).toList();
    static final List<String> PREFERENCE_IDS = List.of("tconstruct", "nuclearcraft");

    private ModUnification() { }

    public static void setup(UnifyRules rules) {
        if (rules.unidict() && Mods.isLoaded("crafttweaker")) {
            Integrations.run("crafttweaker", UniDictScripts::register);
        }
        if (!rules.owners().isEmpty() && rules.integration("nuclearcraft") && Mods.isLoaded("nuclearcraft")) {
            Integrations.run("nuclearcraft", () -> {
                Class<?> config = type("nc.config.NCConfig");
                set(config, "ore_dict_priority", rules.owners().toArray(String[]::new));
                set(config, "ore_dict_priority_bool", true);
                set(config, "ore_dict_raw_material_recipes", true);
            });
        }
    }

    public static void initialized(UnifyRules rules, Supplier<Map<String, ItemStack>> hidden) {
        if (FMLCommonHandler.instance().getSide().isClient() && Mods.isLoaded("jei")) {
            Integrations.run("jei", () -> JeiUnification.register(hidden));
        }
        if (!rules.owners().isEmpty() && rules.integration("tconstruct") && Mods.isLoaded("tconstruct")) {
            Integrations.run("tconstruct", () -> {
                Class<?> recipes = type("slimeknights.tconstruct.library.utils.RecipeUtil");
                call(recipes, "setOrePreferences", (Object) rules.owners().toArray(String[]::new));
                ((Map<?, ?>) get(recipes, "preferenceCache")).clear();
            });
        }
    }

    public static void machines(UnifyRules rules, BiConsumer<String, Consumer<MachineRecipes>> runner) {
        for (Mod mod : all) {
            if (mod.loaded().getAsBoolean()) {
                runner.accept(mod.id(), m -> mod.machines().accept(m, rules));
            }
        }
    }

    public static void needRestart(UnifyRules was, UnifyRules rules, List<String> changed) {
        boolean keepOneChanged = rules.legacyKeepOne() != was.legacyKeepOne();
        if (keepOneChanged && Mods.isLoaded("appliedenergistics2")) {
            changed.add("keepOneEntry for AE2 inputs");
        }
        if (Mods.isLoaded("immersiveengineering")
                && rules.keepDuplicates().contains("immersive_engineering")
                        != was.keepDuplicates().contains("immersive_engineering")) {
            changed.add("keep_duplicates for Immersive Engineering");
        }
        if (classicLoaded()
                && rules.integration("industrial_craft_2_classic") != was.integration("industrial_craft_2_classic")) {
            changed.add("integrations.industrial_craft_2_classic for its scrap box");
        }
        if (Mods.isLoaded("mekanism")) {
            if (rules.replaceInputs().contains("mekanism") != was.replaceInputs().contains("mekanism")) {
                changed.add("replace_inputs for Mekanism");
            }
            if (keepOneChanged) {
                changed.add("keepOneEntry for Mekanism inputs");
            }
        }
        checkPreference(was, rules, changed, "tconstruct", "Tinkers' Construct");
        checkPreference(was, rules, changed, "nuclearcraft", "NuclearCraft");
    }

    public static BiPredicate<EntityVillager.ITradeList, VillagerUnification.Trades> tradeHandler() {
        boolean ie = Mods.isLoaded("immersiveengineering");
        Class<?> buying = ie ? type(IE_VILLAGER + "EmeraldForItemstack") : null;
        Class<?> selling = ie ? type(IE_VILLAGER + "ItemstackForEmerald") : null;
        Class<?> generic = Mods.isLoaded("railcraft")
                ? type("mods.railcraft.common.worldgen.VillagerTrades$GenericTrade")
                : null;
        if (buying == null && selling == null && generic == null) {
            return (_, _) -> false;
        }
        return (trade, trades) -> {
            if (buying != null && buying.isInstance(trade)) {
                trades.swap(trade, "buyingItem", trades::main);
                return true;
            }
            if (selling != null && selling.isInstance(trade)) {
                trades.swap(trade, "sellingItem", trades::main);
                return true;
            }
            if (generic != null && generic.isInstance(trade)) {
                offer(get(trade, "sale"), trades);
                for (Object each : (Object[]) get(trade, "offers")) {
                    offer(each, trades);
                }
                return true;
            }
            return false;
        };
    }

    public static @Nullable Boolean recipeShaped(String className) {
        return SHAPED.get(className);
    }

    public static boolean isIc2Recipe(String className) {
        return className.startsWith(IC2) || className.startsWith(CLASSIC);
    }

    public static List<@Nullable RecipeCell> ic2Cells(IRecipe recipe) {
        String name = recipe.getClass().getName();
        boolean classic = name.startsWith(CLASSIC);
        if (classic && (boolean) callDeclared(recipe, "isInvisible", NO_TYPES)) {
            return List.of();
        }
        Object inputs = get(recipe, "input");
        Item hammer = SHAPED.get(name)
                ? null
                : Item.REGISTRY.getObject(new ResourceLocation(classic
                                ? "ic2c_extras:craftinghammer"
                                : "ic2:forge_hammer"));
        List<@Nullable RecipeCell> cells = new ArrayList<>();
        for (Object input : inputs instanceof Collection<?> list ? list.toArray() : (Object[]) inputs) {
            if (input == null) {
                cells.add(null);
                continue;
            }
            List<?> matching = (List<?>) callDeclared(input, "getInputs", NO_TYPES);
            ItemStack first = matching.isEmpty() ? ItemStack.EMPTY : (ItemStack) matching.getFirst();
            String ore = input.getClass().getSimpleName().equals("RecipeInputOreDict")
                    ? (String) get(input, "input")
                    : !first.isEmpty() && OreDictionary.getOreIDs(first).length > 0
                            ? OreDictionary.getOreName(OreDictionary.getOreIDs(first)[0])
                            : null;
            cells.add("craftingToolForgeHammer".equals(ore) && hammer != null
                            ? new RecipeCell(new ItemStack(hammer, 1, Labels.WILDCARD), null)
                            : new RecipeCell(first, ore));
        }
        return cells;
    }

    public static int recipeSide(IRecipe recipe, boolean height) {
        if (recipe instanceof IShapedRecipe shaped) {
            return height ? shaped.getRecipeHeight() : shaped.getRecipeWidth();
        }
        return (int) callDeclared(recipe, height ? "getRecipeHeight" : "getRecipeLength", NO_TYPES);
    }

    private static Mod mod(String id, String modId, BiConsumer<MachineRecipes, UnifyRules> machines) {
        return new Mod(id, () -> Mods.isLoaded(modId), machines);
    }

    private static boolean classicLoaded() {
        return (Mods.isLoaded("ic2-classic-spmod") || Mods.isLoaded("ic2")) && present(CLASSIC_RECIPES);
    }

    private static void checkPreference(UnifyRules was, UnifyRules rules, List<String> changed, String id,
            String label) {
        if (!Mods.isLoaded(id)) {
            return;
        }
        if (!rules.owners().equals(was.owners())) {
            changed.add("owners for " + label);
        }
        if (rules.integration(id) != was.integration(id)) {
            changed.add("integrations." + id);
        }
    }

    private static void offer(@Nullable Object holder, VillagerUnification.Trades trades) {
        if (holder != null) {
            trades.swap(holder, "obj", original -> {
                ItemStack stack = switch (original) {
                    case ItemStack held -> held;
                    case Item item -> new ItemStack(item);
                    case Block block -> new ItemStack(block);
                    case Enum<?> railcraft -> {
                        try {
                            yield (ItemStack) call(railcraft, "getStack");
                        } catch (IllegalStateException _) {
                            yield null;
                        }
                    }
                    case null, default -> null;
                };
                ItemStack main = trades.main(stack);
                return main == stack ? original : main;
            });
        }
    }

    /**
     * Takes the recipes that match {@code unified} out of {@code recipes}.
     *
     * @return those of them that also match {@code kept}, to add back at the end
     */
    private static <T> List<T> take(Collection<T> recipes, Predicate<T> unified, Predicate<T> kept) {
        List<T> back = new ArrayList<>();
        recipes.removeIf(recipe -> {
            boolean taken = unified.test(recipe);
            if (taken && kept.test(recipe)) {
                back.add(recipe);
            }
            return taken;
        });
        return back;
    }

    private static int key(Object holder, String field) {
        return get(holder, field) instanceof ItemStack stack ? UniDictConfig.key(stack) : 0;
    }

    private static void abyssalCraft(MachineRecipes m, UnifyRules rules) {
        Object recipes = call(call(type("com.shinoow.abyssalcraft.api.recipe.TransmutatorRecipes"), "instance"),
                "getTransmutationList");
        if (recipes instanceof Map<?, ?> map) {
            m.values(map);
        } else {
            m.each(recipes, "output");
        }
    }

    private static void advancedRocketry(MachineRecipes m, UnifyRules rules) {
        Class<?> recipe = type("zmaster587.libVulpes.recipe.RecipesMachine$Recipe");
        Map<?, ?> machines = (Map<?, ?>) get(call(type("zmaster587.libVulpes.recipe.RecipesMachine"), "getInstance"),
                "recipeList");
        for (Object list : machines.values()) {
            for (Object each : (Collection<?>) list) {
                if (recipe.isInstance(each)) {
                    m.each(get(each, "output"), "stack");
                }
            }
        }
    }

    private static void appliedEnergistics2(MachineRecipes m, UnifyRules rules) {
        Object grinder = call(call(call(type("appeng.api.AEApi"), "instance"), "registries"), "grinder");
        List<Object> unified = new ArrayList<>();
        for (Object recipe : (Collection<?>) call(grinder, "getRecipes")) {
            if (m.primaryOutputs(recipe, "out", "optionalOutput", "optionalOutput2")) {
                unified.add(recipe);
            }
        }
        if (!m.startup() || !rules.unidict()) {
            return;
        }
        unified.forEach(recipe -> call(grinder, "removeRecipe", recipe));
        IntSet seen = IntSet.create();
        for (Object recipe : unified) {
            if (rules.legacyKeepOne()) {
                m.outputs(recipe, "in");
            }
            if (seen.add(UniDictConfig.key((ItemStack) call(recipe, "getInput")) + UniDictConfig.key((ItemStack) call(
                                            recipe, "getOutput")))) {
                call(grinder, "addRecipe", recipe);
            }
        }
    }

    private static void astralSorcery(MachineRecipes m, UnifyRules rules) {
        String p = "hellfirepvp.astralsorcery.common.crafting.grindstone.";
        Class<?> plain = type(p + "GrindstoneRecipe");
        for (Object recipe : (Collection<?>) get(type(p + "GrindstoneRecipeRegistry"), "recipes")) {
            if (recipe.getClass() == plain) {
                m.outputs(recipe, "output");
            }
        }
    }

    private static void baseMetals(MachineRecipes m, UnifyRules rules) {
        Class<?> registry = type("com.mcmoddev.lib.registry.CrusherRecipeRegistry");
        Collection<?> recipes = (Collection<?>) call(registry, "getAll");
        m.each(recipes, "output");
        if (!m.startup() || m.unification() == null || !rules.unidict()) {
            return;
        }
        Class<?> item = type("com.mcmoddev.lib.registry.recipe.ArbitraryCrusherRecipe");
        Class<?> ore = type("com.mcmoddev.lib.registry.recipe.OreDictionaryCrusherRecipe");
        Object instance = call(registry, "getInstance");
        List<Object> again = new ArrayList<>();
        for (Object recipe : recipes) {
            boolean stack = item.isInstance(recipe);
            if (stack || ore.isInstance(recipe)) {
                call(instance, "remove", call(recipe, "getRegistryName"));
                Object output = get(recipe, "output");
                Object made = construct(recipe.getClass(),
                        new Class<?>[] { stack ? ItemStack.class : String.class, ItemStack.class }, get(recipe,
                                stack ? "input" : "oreDictSource"),
                        output);
                set(made, "output", output);
                set(made, "registryName", new ResourceLocation("unidict", ((Namespaced) call(made,
                                        "getRegistryName")).path()));
                again.add(made);
            }
        }
        again.forEach(recipe -> call(instance, "register", recipe));
    }

    private static void bloodMagic(MachineRecipes m, UnifyRules rules) {
        Object api = get(type("WayofTime.bloodmagic.api.impl.BloodMagicAPI"), "INSTANCE");
        Set<?> recipes = (Set<?>) get(call(api, "getRecipeRegistrar"), "alchemyRecipes");
        int before = m.written();
        m.each(recipes, "output");
        if (m.written() != before) {
            rehash(recipes);
        }
    }

    private static void chickens(MachineRecipes m, UnifyRules rules) {
        for (Object chicken : (Collection<?>) call(type("com.setycz.chickens.registry.ChickensRegistry"), "getItems")) {
            m.wrapped(chicken, "layItem", "setLayItem");
            m.wrapped(chicken, "dropItem", "setDropItem");
        }
    }

    private static void enderIO(MachineRecipes m, UnifyRules rules) {
        Class<?> basic = type("crazypants.enderio.base.recipe.BasicManyToOneRecipe");
        Object alloys = call(type("crazypants.enderio.base.recipe.alloysmelter.AlloyRecipeManager"), "getInstance");
        for (Object recipe : (Collection<?>) call(alloys, "getRecipes")) {
            if (basic.isInstance(recipe)) {
                m.outputs(recipe, "output");
                m.each(get(get(recipe, "recipe"), "outputs"), "output");
            }
        }
        Object sag = call(type("crazypants.enderio.base.recipe.sagmill.SagMillRecipeManager"), "getInstance");
        for (Object recipe : (Collection<?>) call(sag, "getRecipes")) {
            m.each(get(recipe, "outputs"), "output");
        }
    }

    private static void forestry(MachineRecipes m, UnifyRules rules) {
        for (Object recipe : (Collection<?>) get(type("forestry.factory.recipes.CarpenterRecipeManager"), "recipes")) {
            Object grid = call(recipe, "getCraftingGridRecipe");
            m.outputs(grid, "output");
            if (m.startup() && m.unification() != null && rules.unidict()) {
                set(recipe, "internal", forestryGrid(m, (ShapedOreRecipe) grid));
            }
        }
        Set<?> centrifuge = (Set<?>) get(type("forestry.factory.recipes.CentrifugeRecipeManager"), "recipes");
        boolean changed = false;
        for (Object recipe : centrifuge) {
            changed |= m.keys(recipe, "outputs");
        }
        if (changed) {
            rehash(centrifuge);
        }
        m.table("forestry.factory.recipes.SqueezerRecipeManager", "containerRecipes", "remnants");
    }

    static Object forestryGrid(MachineRecipes m, ShapedOreRecipe recipe) {
        List<Ingredient> inputs = recipe.getIngredients();
        int width = recipe.getRecipeWidth();
        int side = 0;
        Char2ObjMap<Object> keys = Char2ObjMap.create();
        for (int i = 0; i < inputs.size(); i++) {
            ItemStack[] stacks = inputs.get(i).getMatchingStacks();
            Object input = inputs.get(i) instanceof OreIngredient ore
                    ? ore.getOreName()
                    : stacks.length == 0 ? null : stacks[0];
            if (m.label(input) instanceof Unified label && label.kind() != null) {
                input = label.kind() + label.resource();
            }
            if (input != null) {
                keys.put((char) ('A' + i), input);
                side = Math.max(side, Math.max(i % width, i / width) + 1);
            }
        }
        List<Object> shape = new ArrayList<>();
        for (int y = 0; y < side; y++) {
            StringBuilder row = new StringBuilder(side);
            for (int x = 0; x < side; x++) {
                char letter = (char) ('A' + y * width + x);
                row.append(x < width && keys.containsKey(letter) ? letter : ' ');
            }
            shape.add(row.toString());
        }
        keys.forEach((letter, input) -> {
            shape.add(letter);
            shape.add(input);
        });
        ShapedOreRecipe made = (ShapedOreRecipe) construct(recipe.getClass(),
                new Class<?>[] { ItemStack.class, Object[].class }, recipe.getRecipeOutput(), shape.toArray());
        // The constructor copies the output, which a reload has to recognise
        set(made, "output", get(recipe, "output"));
        if (recipe.getRegistryName() != null) {
            made.setRegistryName(recipe.getRegistryName());
        }
        return made;
    }

    private static void immersiveEngineering(MachineRecipes m, UnifyRules rules) {
        String crafting = "blusunrize.immersiveengineering.api.crafting.";
        Class<?> recycling = type("blusunrize.immersiveengineering.common.crafting.ArcRecyclingRecipe");
        boolean unique = !rules.keepDuplicates().contains("immersive_engineering");
        m.table(crafting + "AlloyRecipe", "recipeList", "output");
        m.table(crafting + "BlastFurnaceRecipe", "recipeList", "output", "slag");
        m.table(crafting + "CokeOvenRecipe", "recipeList", "output");
        for (Object recipe : (Collection<?>) get(type(crafting + "ArcFurnaceRecipe"), "recipeList")) {
            if ((recycling.isInstance(recipe) ? m.keys(recipe, "outputs") : m.outputs(recipe, "output", "slag"))
                    | m.outputs(recipe, "outputList")) {
                call(recipe, "setupJEI");
            }
        }
        List<?> crusher = (List<?>) get(type(crafting + "CrusherRecipe"), "recipeList");
        for (Object recipe : crusher) {
            int before = m.written();
            m.primaryOutputs(recipe, "output", "secondaryOutput", "outputList");
            if (m.written() != before) {
                call(recipe, "setupJEI");
            }
        }
        Collection<?> press = (Collection<?>) call(get(type(crafting + "MetalPressRecipe"), "recipeList"), "values");
        for (Object recipe : press) {
            if (m.outputs(recipe, "output") | m.outputs(recipe, "outputList")) {
                call(recipe, "setupJEI");
            }
        }
        if (!m.startup()) {
            return;
        }
        if (rules.unidict()) {
            uniDictMultiblocks(m, crafting, recycling, unique);
        } else if (unique) {
            Set<String> seen = new HashSet<>();
            crusher.removeIf(r -> !seen.add(ieIngredient(get(r, "input")) + ">" + ieName(get(r, "output"))));
            seen.clear();
            press.removeIf(r -> !seen.add(ieIngredient(get(r, "input")) + "|" + ieIngredient(get(r, "mold")) + ">"
                            + ieName(get(r, "output"))));
        }
    }

    @SuppressWarnings("unchecked")
    private static void uniDictMultiblocks(MachineRecipes m, String crafting, Class<?> recycling, boolean unique) {
        List<Object> arc = (List<Object>) get(type(crafting + "ArcFurnaceRecipe"), "recipeList");
        arc.addAll(take(arc, r -> recycling.isInstance(r)
                        ? get(r, "outputs") instanceof Map<?, ?> out && !out.isEmpty()
                        : m.label(get(r, "output")) != null || m.label(get(r, "slag")) != null,
                _ -> true));
        Predicate<Object> unified = r -> m.label(get(r, "output")) != null;
        IntSet seen = IntSet.create();
        List<Object> crusher = (List<Object>) get(type(crafting + "CrusherRecipe"), "recipeList");
        crusher.addAll(take(crusher, unified, r -> {
            int k = unique ? UniDictConfig.key(ieCrushed(r)) + key(r, "output") : 0;
            return k == 0 || seen.add(k);
        }));
        seen.clear();
        Multimap<Object, Object> press = (Multimap<Object, Object>) get(type(crafting + "MetalPressRecipe"),
                "recipeList");
        // UniDict leaves the input out, so a mold presses one recipe for each output
        List<Object> back = take(press.values(), unified, r -> seen.add(key(r, "output") + key(get(r, "mold"),
                                        "stack")));
        back.forEach(r -> press.put(get(r, "mold"), r));
    }

    private static ItemStack ieCrushed(Object recipe) {
        Object input = get(recipe, "input");
        for (Object ore : Arrays.asList(get(recipe, "oreInputString"), get(input, "oreName"))) {
            if (ore instanceof String name && OreDictionary.doesOreNameExist(name)) {
                List<ItemStack> stacks = OreDictionary.getOres(name, false);
                if (!stacks.isEmpty()) {
                    return stacks.getFirst();
                }
            }
        }
        return get(input, "stack") instanceof ItemStack stack ? stack : ItemStack.EMPTY;
    }

    private static String ieIngredient(@Nullable Object ingredient) {
        if (ingredient == null) {
            return "";
        }
        Object ore = field(ingredient.getClass(), "oreName") != null ? get(ingredient, "oreName") : null;
        if (ore != null) {
            return "ore:" + ore;
        }
        Object stack = field(ingredient.getClass(), "stack") != null ? get(ingredient, "stack") : null;
        return stack instanceof ItemStack held ? ieName(held) : String.valueOf(ingredient);
    }

    private static String ieName(Object stack) {
        return stack instanceof ItemStack held && !held.isEmpty() ? Labels.ITEM.name(held) : "";
    }

    private static void industrialCraft2(MachineRecipes m, UnifyRules rules) {
        if (present(CLASSIC_RECIPES)) {
            return;
        }
        Class<?> recipes = type("ic2.api.recipe.Recipes");
        for (String machine : IC2_MACHINES) {
            Object manager = get(recipes, machine);
            if (manager == null || field(manager.getClass(), "recipes") == null) {
                continue;
            }
            ObjSet<Object> done = ObjSet.identity();
            ic2Outputs(m, ((Map<?, ?>) get(manager, "recipes")).values(), done);
            for (Object cached : ((Map<?, ?>) get(manager, "recipeCache")).values()) {
                ic2Outputs(m, (Collection<?>) cached, done);
            }
            ic2Outputs(m, (Collection<?>) get(manager, "uncacheableRecipes"), done);
        }
        m.each(get(get(recipes, "scrapboxDrops"), "drops"), "item");
        if (present("ic2.core.block.steam.TileEntityCokeKiln")) {
            Object kiln = get(type("ic2.core.block.steam.TileEntityCokeKiln"), "recipeManager");
            Class<?> item = type("ic2.core.recipe.dynamic.RecipeOutputItemStack");
            for (Object recipe : ((Map<?, ?>) get(kiln, "recipes")).values()) {
                for (Object output : (Collection<?>) call(recipe, "getOutputIngredients")) {
                    if (item.isInstance(output)) {
                        m.outputs(output, "ingredient");
                    }
                }
            }
        }
    }

    private static void ic2Outputs(MachineRecipes m, Collection<?> recipes, ObjSet<Object> done) {
        for (Object recipe : recipes) {
            if (done.add(recipe)) {
                m.outputs(recipe, "output");
            }
        }
    }

    private static void industrialCraft2Classic(MachineRecipes m, UnifyRules rules) {
        Class<?> recipes = type(CLASSIC_RECIPES);
        for (String machine : new String[] { "macerator", "compressor", "extractor", "sawMill", "recycler" }) {
            classicOutputs(m, get(recipes, machine));
        }
        if (present("trinsdar.ic2c_extras.recipes.Ic2cExtrasRecipes")) {
            Class<?> extras = type("trinsdar.ic2c_extras.recipes.Ic2cExtrasRecipes");
            for (String machine : new String[] {
                    "rolling", "extruding", "cutting", "oreWashingPlant", "thermalCentrifuge"
            }) {
                classicOutputs(m, get(extras, machine));
            }
        }
        for (Object recipe : (Collection<?>) call(get(recipes, "advCrafting"), "getRecipes")) {
            if (recipe != null && (boolean) call(recipe, "isInvisible")) {
                m.outputs(recipe, "output");
            }
        }
        if (!m.startup() || m.unification() == null) {
            return;
        }
        Object scrap = get(recipes, "scrapboxDrops");
        for (Object drop : new ArrayList<>((Collection<?>) call(scrap, "getEntries"))) {
            ItemStack stack = (ItemStack) call(drop, "getDrop");
            ItemStack main = m.main(stack);
            if (main != stack) {
                call(scrap, "removeDrop", drop);
                call(scrap, "addDrop", main, call(drop, "getRawChance"));
            }
        }
    }

    private static void classicOutputs(MachineRecipes m, Object machine) {
        for (Object entry : (Collection<?>) call(machine, "getRecipeMap")) {
            Object output = get(entry, "output");
            if ((boolean) call(output, "canOverride")) {
                m.outputs(output, "items", "stack");
            }
        }
    }

    private static void magneticraft(MachineRecipes m, UnifyRules rules) {
        String p = "com.cout970.magneticraft.api.internal.registries.machines.";
        m.each(call(get(type(p + "crushingtable.CrushingTableRecipeManager"), "INSTANCE"), "getRecipes"), "output");
        m.each(call(get(type(p + "grinder.GrinderRecipeManager"), "INSTANCE"), "getRecipes"), "primaryOutput",
                "secondaryOutput");
        m.each(call(get(type(p + "sieve.SieveRecipeManager"), "INSTANCE"), "getRecipes"), "primary", "secondary",
                "tertiary");
        Class<?> pair = type("kotlin.Pair");
        Class<?>[] args = { Object.class, Object.class };
        for (Object recipe : (Collection<?>) call(get(type(p + "sluicebox.SluiceBoxRecipeManager"), "INSTANCE"),
                "getRecipes")) {
            List<?> current = (List<?>) get(recipe, "outputs");
            List<Object> outputs = new ArrayList<>(current.size());
            boolean same = true;
            for (Object each : current) {
                ItemStack stack = (ItemStack) get(each, "first");
                ItemStack next = m.swap(stack);
                outputs.add(next == stack ? each : construct(pair, args, next, get(each, "second")));
                same &= next == stack;
            }
            if (!same) {
                set(recipe, "outputs", outputs);
            }
        }
    }

    private static void mekanism(MachineRecipes m, UnifyRules rules) {
        boolean inputs = m.startup() && rules.replaceInputs().contains("mekanism");
        Class<?> types = type("mekanism.common.recipe.RecipeHandler$Recipe");
        if (rules.unidict() && m.unification() != null) {
            for (String name : MEK_UNIDICT) {
                if (field(types, name) != null) {
                    mekanismUniDict(m, get(types, name), inputs, rules.legacyKeepOne());
                }
            }
            return;
        }
        for (Object recipeType : (Iterable<?>) call(types, "values")) {
            @SuppressWarnings("unchecked") Map<Object, Object> recipes = (Map<Object, Object>) call(recipeType, "get");
            boolean rekey = false;
            for (Object recipe : recipes.values()) {
                m.outputs(get(recipe, "recipeOutput"), MEK_OUT);
                rekey |= inputs && m.outputs(get(recipe, "recipeInput"), MEK_IN);
            }
            if (rekey) {
                List<Object> all = new ArrayList<>(recipes.values());
                recipes.clear();
                for (Object recipe : all) {
                    Object copy = call(recipe, "copy");
                    recipes.putIfAbsent(get(copy, "recipeInput"), copy);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void mekanismUniDict(MachineRecipes m, Object type, boolean replace, boolean keepOne) {
        Map<Object, Object> recipes = (Map<Object, Object>) call(type, "get");
        Obj2ObjOrderedMap<Object, Object> unified = Obj2ObjMap.linked();
        Set<List<Object>> seen = new HashSet<>();
        for (Object recipe : new ArrayList<>(recipes.values())) {
            Object output = get(recipe, "recipeOutput");
            Unified first = firstLabel(m, output, "output", "primaryOutput", "itemOutput");
            Unified second = field(output.getClass(), "primaryOutput") != null
                    ? m.label(get(output, "secondaryOutput"))
                    : null;
            m.outputs(output, MEK_OUT);
            Object input = get(recipe, "recipeInput");
            ItemStack stack = null;
            for (String name : MEK_IN) {
                if (field(input.getClass(), name) != null && get(input, name) instanceof ItemStack held) {
                    stack = held;
                }
            }
            Unified from = m.label(stack);
            if (!m.startup() || first == null || from == null) {
                continue;
            }
            recipes.remove(input);
            Object by = replace ? from.kind() : UniDictConfig.key(keepOne ? from.main() : stack);
            if (seen.add(Arrays.asList(first.label(), second == null ? null : second.label(), by))) {
                if (replace || keepOne) {
                    m.outputs(input, MEK_IN);
                }
                unified.put(input, recipe);
            }
        }
        recipes.putAll(unified.asMap());
    }

    private static @Nullable Unified firstLabel(MachineRecipes m, Object holder, String... names) {
        for (String name : names) {
            if (field(holder.getClass(), name) != null) {
                Unified label = m.label(get(holder, name));
                if (label != null) {
                    return label;
                }
            }
        }
        return null;
    }

    private static void railcraft(MachineRecipes m, UnifyRules rules) {
        Class<?> crafters = type("mods.railcraft.api.crafting.Crafters");
        Collection<?> smelting = (Collection<?>) call(call(crafters, "blastFurnace"), "getRecipes");
        railcraftLast(m, smelting, r -> call(r, "getOutput"));
        for (Object recipe : smelting) {
            m.holding(recipe, call(recipe, "getOutput"));
        }
        Class<?> entry = type("mods.railcraft.common.util.crafting.RockCrusherCrafter$OutputEntry");
        for (Object recipe : (Collection<?>) call(call(crafters, "rockCrusher"), "getRecipes")) {
            for (Object output : (Collection<?>) call(recipe, "getOutputs")) {
                if (entry.isInstance(output)) {
                    m.outputs(output, "output");
                }
            }
        }
        Class<?> rolling = type("mods.railcraft.common.util.crafting.RollingMachineCrafter$RollingRecipe");
        Collection<?> rolled = (Collection<?>) call(call(crafters, "rollingMachine"), "getRecipes");
        railcraftLast(m, rolled, r -> ((IRecipe) r).getRecipeOutput());
        for (Object recipe : rolled) {
            if (rolling.isInstance(recipe)) {
                IRecipe inner = (IRecipe) get(recipe, "recipe");
                m.holding(inner, inner.getRecipeOutput());
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void railcraftLast(MachineRecipes m, Collection<?> recipes, Function<Object, Object> output) {
        if (m.startup() && m.unification() != null && m.unification().rules().unidict()) {
            List<Object> all = (List<Object>) callDeclared(recipes, "delegate", NO_TYPES);
            all.addAll(take(all, r -> m.label(output.apply(r)) != null, _ -> true));
        }
    }

    private static void techReborn(MachineRecipes m, UnifyRules rules) {
        for (Object recipe : (Collection<?>) get(type("reborncore.api.recipe.RecipeHandler"), "recipeList")) {
            m.outputs(recipe, "outputs");
            if (!(boolean) call(recipe, "useOreDic")) {
                m.outputs(recipe, "inputs");
            }
        }
        Class<?> recipes = type("techreborn.api.recipe.Recipes");
        for (String machine : TR_MACHINES) {
            Object handler = get(recipes, machine);
            if (handler != null) {
                m.each(call(handler, "getRecipes"), "itemOutputs");
            }
        }
        m.table("techreborn.api.reactor.FusionReactorRecipeHelper", "reactorRecipes", "output");
    }

    private static void thermalExpansion(MachineRecipes m, UnifyRules rules) {
        String p = "cofh.thermalexpansion.util.managers.machine.";
        boolean legacy = rules.unidict();
        String[] outIn = legacy ? new String[] { "output", "input" } : new String[] { "output" };
        String[] ps = legacy
                ? new String[] { "primaryOutput", "secondaryOutput", "primaryInput", "secondaryInput" }
                : new String[] { "primaryOutput", "secondaryOutput" };
        String[] psi = legacy
                ? new String[] { "primaryOutput", "secondaryOutput", "input" }
                : new String[] { "primaryOutput", "secondaryOutput" };
        for (String mode : TE_COMPACTOR) {
            m.table(p + "CompactorManager", mode, outIn);
        }
        m.table(p + "SmelterManager", "recipeMap", ps);
        m.table(p + "RefineryManager", "recipeMap", "outputItem");
        m.table(p + "FurnaceManager", "recipeMap", outIn);
        m.table(p + "PulverizerManager", "recipeMap", psi);
    }

    private static void draconicEvolution(MachineRecipes m, UnifyRules rules) {
        Class<?> registry = type("com.brandon3055.draconicevolution.lib.OreDoublingRegistry");
        Set<String> ignored = rules.furnace().ignoreOutputs();
        for (String doubling : new String[] { "oreRecipes", "stackToStackRecipes" }) {
            boolean skipped = rules.unidict() && doubling.equals("stackToStackRecipes");
            m.values((Map<?, ?>) get(registry, doubling), output -> skipped || Integrations.listed(ignored, output));
        }
    }

    public record RecipeCell(ItemStack first, @Nullable Object name) { }

    record Mod(String id, BooleanSupplier loaded, BiConsumer<MachineRecipes, UnifyRules> machines) implements Keyed { }

}
