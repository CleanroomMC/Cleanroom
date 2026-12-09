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

import com.cleanroommc.cleanroom.common.crafting.FurnaceIndex;
import com.cleanroommc.cleanroom.common.crafting.FurnaceLookup;
import com.cleanroommc.cleanroom.compatibility.unify.JeiUnification;
import com.cleanroommc.cleanroom.compatibility.unify.ModUnification;
import com.cleanroommc.cleanroom.compatibility.unify.UniDictScripts;
import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.strata.StrataSystem;
import com.cleanroommc.cleanroom.strata.VanillaFuels;
import com.cleanroommc.cleanroom.strata.VanillaSmelting;
import com.cleanroommc.cleanroom.strata.Vein;
import com.cleanroommc.cleanroom.strata.event.RecipesRebuiltEvent;
import com.cleanroommc.cleanroom.strata.event.VeinChangedEvent;
import com.cleanroommc.cleanroom.strata.event.VeinReloadedEvent;
import com.cleanroommc.cleanroom.unify.Unification.Unified;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2FloatMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import org.jspecify.annotations.Nullable;

import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.world.BlockEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Unifies what the crafting grid doesn't hold, where UniDict did. The furnace, villager trades, machine recipes and
 * what JEI hides follow every change of the item labels or the unify rules, whether a reload, a client's sync, a
 * server stop or a client leaving its server. The last two go back to the startup state.
 * <p>
 * What single mods need sits in {@link ModUnification}. Some of it only runs once, so a change to the rules it reads
 * needs a restart, though the outputs of the recipes that stay still follow every change.
 */
public final class Integrations {

    private static final Obj2ObjMap<String, OriginalSnapshot> MACHINES = Obj2ObjMap.create();

    private static volatile @Nullable Unification startup;
    private static volatile VanillaSmelting.@Nullable Smelting startupSmelting;
    private static @Nullable LabelIndex<ItemStack> appliedLabels;
    private static @Nullable UnifyRules appliedRules;
    private static VanillaSmelting.@Nullable Smelting appliedSmelting;

    private Integrations() { }

    public static boolean isInitialized() {
        return Unification.isInitialized();
    }

    /**
     * {@code ModLoading.preinitializeMods}, after preInit and Strata's setup.
     */
    public static void setup() {
        ModUnification.setup(Unification.RULES.prepareNow());
    }

    /**
     * {@code ModLoading.initializeMods}, after init. JEI has its plugins and starts once loading completes.
     */
    public static void initialized() {
        Unification.initialized();
        ModUnification.initialized(Unification.RULES.live(), () -> hidden(Unification.live()));
    }

    /**
     * {@code ModLoading.initializeMods}, after the crafting recipes settled.
     */
    public static void loaded() {
        Map<Vein<?, ?>, Object> prepared = StrataSystem.pipeline()
                .prepareNow(List.of(VanillaSmelting.SMELTING, VanillaFuels.FUELS));
        VanillaSmelting.Smelting smelting = (VanillaSmelting.Smelting) prepared.getOrDefault(VanillaSmelting.SMELTING,
                VanillaSmelting.Smelting.EMPTY);
        Unification unification = Unification.live();
        startup = unification;
        startupSmelting = smelting;
        tables(unification, smelting, true);
        if (FMLCommonHandler.instance().getSide().isClient()) {
            JeiUnification.updateCrafting();
            Events.on(RecipesRebuiltEvent.class).listen(event -> {
                if (event.side().isClient()) {
                    JeiUnification.updateCrafting();
                }
            });
        }
        Events.on(VeinReloadedEvent.class).listen(Integrations::reloaded);
        Events.on(VeinChangedEvent.class).listen(Integrations::changed);
        Events.on(BlockEvent.HarvestDropsEvent.class).at(Event.Priority.LOW).listen(Integrations::harvestDrops);
        Events.on(LivingDropsEvent.class).at(Event.Priority.LOW).listen(Integrations::livingDrops);
    }

    /**
     * Runs an integration, logging what it throws.
     */
    public static void run(String id, Runnable integration) {
        try {
            integration.run();
        } catch (RuntimeException | LinkageError e) {
            CleanroomLog.unify()
                    .error("The {} unification failed partway, and what it changed before then stays", id, e);
        }
    }

    /**
     * Whether {@code names} lists the stack's meta or its whole item.
     */
    public static boolean listed(Set<String> names, ItemStack stack) {
        return !names.isEmpty()
                && (names.contains(Labels.ITEM.name(stack))
                        || names.contains(String.valueOf(stack.getItem().getRegistryName())));
    }

    static void unifyHarvestDrops(List<ItemStack> drops, Unification unification) {
        for (int i = 0; i < drops.size(); i++) {
            ItemStack stack = drops.get(i);
            ItemStack main = unifyDrop(stack, unification);
            if (main != stack) {
                drops.set(i, main);
            }
        }
    }

    static void unifyLivingDrops(List<EntityItem> drops, Unification unification) {
        for (EntityItem entity : drops) {
            ItemStack stack = entity.getItem();
            ItemStack main = unifyDrop(stack, unification);
            if (main != stack) {
                entity.setItem(main);
            }
        }
    }

    /**
     * The elements to hide, by name. These are the non-main elements of every label the hide rules pick, excluding
     * listed items and wildcard stacks. Empty while {@code integrations.jei} is off.
     */
    static Map<String, ItemStack> hidden(Unification unification) {
        if (!unification.rules().integration("jei")) {
            return Map.of();
        }
        UnifyRules.Hide hide = unification.rules().hide();
        Obj2ObjOrderedMap<String, ItemStack> hidden = Obj2ObjMap.linked();
        for (Unified label : unification) {
            if (!hide.labels().picks(label.target())) {
                continue;
            }
            for (ItemStack element : label) {
                if (!label.isMain(element)
                        && element.getMetadata() != Labels.WILDCARD
                        && !listed(hide.items(), element)) {
                    hidden.putIfAbsent(Labels.ITEM.name(element), element);
                }
            }
        }
        return hidden.asMap();
    }

    /**
     * Replaces the furnace's tables by its base tables unified, or by the base tables alone when
     * {@code unification} is null.
     */
    static void furnace(@Nullable Unification unification) {
        furnace(unification, VanillaSmelting.Smelting.EMPTY);
    }

    static void furnace(@Nullable Unification unification, VanillaSmelting.Smelting dataSmelting) {
        if (!FurnaceLookup.tracked()) {
            CleanroomLog.unify().warn("A mod replaced the furnace's recipe tables, so its recipes aren't unified");
            return;
        }
        VanillaSmelting.Applied layered = dataSmelting.apply(FurnaceLookup.baseSmelting(),
                FurnaceLookup.baseExperience());
        Map<ItemStack, ItemStack> smelting = layered.smelting();
        Map<ItemStack, Float> experience = layered.experience();
        if (unification == null) {
            FurnaceLookup.install(UniDictScripts.smelting(smelting, Unification.live()), Map.of(), experience,
                    Map.of());
            return;
        }
        Smelting unified = smelting(smelting, experience, unification);
        FurnaceLookup.install(UniDictScripts.smelting(unified.smelting(), unification), unified.inputs(),
                unified.experience(), unified.outputs());
        if (unified.changed() > 0) {
            CleanroomLog.unify().info("Unified {} smelting recipe(s)", unified.changed());
        }
    }

    /**
     * Points outputs at main elements. With input replacement, each input label smelts once, from its main input,
     * unless an input that stays smelts there already, such as an ignored one. The recipe that's left stands for every
     * recipe of its input label, so the furnace's tables know which ones a mod means when it changes or removes it.
     */
    static Smelting smelting(Map<ItemStack, ItemStack> base, Map<ItemStack, Float> experience,
            Unification unification) {
        UnifyRules.Furnace rules = unification.rules().furnace();
        boolean inputs = unification.rules().replaceInputs().contains("furnace");
        Map<ItemStack, ItemStack> smelting = new Obj2ObjLinkedMap<ItemStack, ItemStack>().asMap();
        Map<ItemStack, List<ItemStack>> inputsOf = new HashMap<>();
        Map<ItemStack, List<ItemStack>> outputsOf = new HashMap<>();
        List<Map.Entry<ItemStack, ItemStack>> moved = new ArrayList<>();

        // Recipes can share one output instance, so experience is laid out again from the outputs that stay
        FurnaceIndex rewards = keys(experience);
        Obj2FloatMap<ItemStack> xp = Obj2FloatMap.identity();
        ObjSet<ItemStack> replaced = ObjSet.identity();
        int changed = 0;
        for (Map.Entry<ItemStack, ItemStack> recipe : base.entrySet()) {
            ItemStack input = recipe.getKey();
            ItemStack output = recipe.getValue();
            boolean kept = unification.of(output) == null
                    || listed(rules.ignoreOutputs(), output)
                    || listed(rules.ignoreInputs(), input);
            if (!kept && inputs && unification.of(input) != null) {
                moved.add(recipe);
                replaced.add(output);
                changed++;
                continue;
            }
            ItemStack main = kept ? output : unification.main(output);
            if (main != output) {
                replaced.add(output);
                changed++;
            }
            smelting.put(input, main);
            reward(experience, rewards, output, main, xp, outputsOf);
        }
        if (!moved.isEmpty()) {
            FurnaceIndex staying = keys(smelting);
            Map<Object, ItemStack> targets = new HashMap<>();
            for (Map.Entry<ItemStack, ItemStack> recipe : moved) {
                Unified in = unification.of(recipe.getKey());
                // UniDict smelts each output from one input of each kind
                Object label = unification.rules().unidict() && in.kind() != null
                        ? Map.entry(unification.of(recipe.getValue()).label(), in.kind())
                        : in.label();
                ItemStack target = targets.get(label);
                if (target == null) {
                    ItemStack input = unification.main(recipe.getKey());
                    target = staying.result(input);
                    if (target == ItemStack.EMPTY) {
                        target = input;
                        ItemStack main = unification.main(recipe.getValue());
                        smelting.put(input, main);
                        reward(experience, rewards, recipe.getValue(), main, xp, outputsOf);
                    }
                    targets.put(label, target);
                }
                if (target != recipe.getKey()) {
                    inputsOf.computeIfAbsent(target, _ -> new ArrayList<>()).add(recipe.getKey());
                }
            }
        }
        Map<ItemStack, Float> outputs = new Obj2ObjLinkedMap<>(experience).asMap();
        replaced.forEach(outputs::remove);
        xp.forEach(outputs::put);
        return new Smelting(smelting, inputsOf, outputs, outputsOf, changed);
    }

    /**
     * An index that finds a table's keys rather than its values.
     */
    private static FurnaceIndex keys(Map<ItemStack, ?> table) {
        Map<ItemStack, ItemStack> keys = new Obj2ObjLinkedMap<ItemStack, ItemStack>().asMap();
        table.keySet().forEach(key -> keys.put(key, key));
        return FurnaceIndex.of(keys, Map.of());
    }

    /**
     * Gives {@code main} the experience of the {@code output} it stands for, which is the entry of another output of
     * the same item and meta when {@code output} has none.
     */
    private static void reward(Map<ItemStack, Float> experience, FurnaceIndex rewards, ItemStack output, ItemStack main,
            Obj2FloatMap<ItemStack> xp, Map<ItemStack, List<ItemStack>> outputsOf) {
        ItemStack source = experience.containsKey(output) || main == output ? output : rewards.result(output);
        Float value = experience.get(source);
        if (value == null) {
            return;
        }
        xp.putIfAbsent(main, value);
        if (main != output) {
            outputsOf.put(main, List.of(source));
        }
    }

    private static ItemStack unifyDrop(ItemStack stack, Unification unification) {
        return stack.isEmpty() || stack.hasTagCompound() ? stack : unification.main(stack);
    }

    private static void harvestDrops(BlockEvent.HarvestDropsEvent event) {
        Unification unification = dropping(event.getWorld());
        if (unification != null) {
            unifyHarvestDrops(event.getDrops(), unification);
        }
    }

    private static void livingDrops(LivingDropsEvent event) {
        Unification unification = dropping(event.getEntityLiving().world);
        if (unification != null) {
            unifyLivingDrops(event.getDrops(), unification);
        }
    }

    /**
     * What unifies the drops of {@code world}, null when nothing does.
     */
    private static @Nullable Unification dropping(World world) {
        if (world.isRemote) {
            return null;
        }
        Unification unification = Unification.live();
        return unification.isEnabled("drops", false) && !unification.unified().isEmpty() ? unification : null;
    }

    private static boolean unifies(Vein<?, ?> vein) {
        return vein == Labels.ITEM.vein() || vein == Unification.RULES || vein == VanillaSmelting.SMELTING;
    }

    private static void reloaded(VeinReloadedEvent event) {
        if (unifies(event.vein())) {
            refresh();
        }
    }

    /**
     * A server stop and a client leaving its server reset these categories without a reload, back to the values they
     * started with.
     */
    private static void changed(VeinChangedEvent event) {
        Unification first = startup;
        VanillaSmelting.Smelting firstSmelting = startupSmelting;
        if (unifies(event.vein())
                && first != null
                && Labels.ITEM.live() == first.index()
                && Unification.RULES.live() == first.rules()
                && VanillaSmelting.SMELTING.live() == firstSmelting) {
            refresh();
        }
    }

    private static void refresh() {
        Unification unification = Unification.live();
        VanillaSmelting.Smelting smelting = VanillaSmelting.SMELTING.live();
        FMLCommonHandler fml = FMLCommonHandler.instance();
        boolean client = fml.getEffectiveSide().isClient();
        if (client) {
            JeiUnification.hide(hidden(unification));
        }
        // Singleplayer and LAN hosts share the tables with their integrated server, which unifies them
        if (!client || fml.getMinecraftServerInstance() == null) {
            tables(unification, smelting, false);
        }
    }

    /**
     * Unifies the furnace, the villager trades and the machine recipes. Runs once per unique state
     * so a batch that changed multiple categories doesn't run it twice.
     */
    private static synchronized void tables(Unification unification, VanillaSmelting.Smelting smelting,
            boolean atStartup) {
        boolean unifyChanged = unification.index() != appliedLabels || unification.rules() != appliedRules;
        if (!unifyChanged && smelting == appliedSmelting) {
            return;
        }
        appliedLabels = unification.index();
        appliedRules = unification.rules();
        appliedSmelting = smelting;
        UnifyRules rules = unification.rules();
        boolean any = !unification.unified().isEmpty();
        if (unifyChanged && !atStartup) {
            restartOnly(rules);
        }
        run("furnace", () -> furnace(any && rules.integration("furnace") ? unification : null, smelting));
        if (FMLCommonHandler.instance().getSide().isClient()) {
            JeiUnification.updateSmelting();
        }
        if (!unifyChanged) {
            return;
        }
        run("villager", () -> VillagerUnification.templates(any && rules.integration("villager") ? unification : null));
        ModUnification.machines(rules, (id, action) -> {
            OriginalSnapshot originals = MACHINES.computeIfAbsent(id, _ -> new OriginalSnapshot());
            boolean on = any && rules.integration(id);
            if (!on && originals.isEmpty()) {
                return;
            }
            MachineRecipes recipes = new MachineRecipes(on ? unification : null, originals, atStartup);
            run(id, () -> action.accept(recipes));
            originals.settle();
            if (recipes.changed > 0) {
                CleanroomLog.unify().info("[{}] Unified {} machine output(s)", id, recipes.changed);
            }
        });
    }

    /**
     * Warns about the rules a reload changed that only an integration run at startup reads.
     */
    private static void restartOnly(UnifyRules rules) {
        Unification first = startup;
        if (first == null) {
            return;
        }
        List<String> changed = new ArrayList<>();
        ModUnification.needRestart(first.rules(), rules, changed);
        if (!changed.isEmpty()) {
            CleanroomLog.unify()
                    .warn("unify.json changed rules that only apply after a restart, {}", String.join(", ", changed));
        }
    }

    /**
     * @param inputs  the other base inputs each live input represents
     * @param outputs the base experience keys each live output represents
     */
    record Smelting(Map<ItemStack, ItemStack> smelting,
            Map<ItemStack, List<ItemStack>> inputs,
            Map<ItemStack, Float> experience,
            Map<ItemStack, List<ItemStack>> outputs,
            int changed) { }

}
