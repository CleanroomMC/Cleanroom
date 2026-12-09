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

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.cleanroom.common.item.StackCapabilities;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.label.LabelIndex;
import com.cleanroommc.cleanroom.label.Labels;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.condition.Conditions;
import com.cleanroommc.cleanroom.strata.condition.LegacyConditions;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.event.RecipesRebuiltEvent;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import com.cleanroommc.cleanroom.unify.Unification;
import com.cleanroommc.cleanroom.unify.UnifyRules;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.inventory.Slot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.crafting.CraftingManager;
import net.minecraft.item.crafting.IRecipe;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.stats.RecipeBookServer;
import net.minecraft.util.JsonUtils;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.JsonContext;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.registries.ForgeRegistry;
import net.minecraftforge.registries.GameData;
import net.minecraftforge.registries.RegistryManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Recipes as a synced DATA category. Code contributes or edits {@link IRecipe} instances directly. Recipes loaded from
 * files retain their JSON as UTF-8 bytes.
 */
public final class VanillaRecipes {

    private static final Stratum REGISTRY = Stratum.code("registry", false);
    private static final Stratum EDITS = Stratum.code("registry", true);
    private static final ScopedValue<Boolean> DATA_NAMES = ScopedValue.newInstance();
    private static final ScopedValue<Map<Namespaced, IRecipe>> CHECKED = ScopedValue.newInstance();

    public static final Vein<IRecipe, Recipes> RECIPES = Vein
            .server("recipes", Decoder.json(VanillaRecipes::decodeEntry).ownLegacyConditions())
            .legacyAssets()
            .after(Labels.ITEM.vein(), Unification.RULES)
            .merge(VanillaRecipes::files)
            .finish(VanillaRecipes::rebuild)
            .empty(Recipes.EMPTY)
            .check(VanillaRecipes::check)
            .sync(RecipeSync.SCHEMA)
            .onApply(Side.CLIENT, VanillaRecipes::applied)
            .build();

    private static Map<Namespaced, Recipe> vanilla = Map.of();
    static volatile State state = new State();
    static volatile @Nullable State frozen;
    private static List<Namespaced> head = List.of();
    private static List<Deposit<Recipe>> files = List.of();
    private static Obj2ObjMap<Namespaced, IRecipe> strataCode = Obj2ObjMap.of();
    private static Obj2ObjMap<Namespaced, IRecipe> strataEdits = Obj2ObjMap.of();
    private static volatile int rebuilds;
    private static volatile int announced;
    private static boolean serverRebuilt;

    private VanillaRecipes() { }

    public static @Nullable IRecipe get(Namespaced id) {
        ResourceLocation key = Deposit.location(id);
        return CHECKED.isBound() ? CHECKED.get().get(key) : CraftingManager.REGISTRY.getObject(key);
    }

    private static IRecipe decodeEntry(JsonElement json) {
        JsonObject object = JsonUtils.getJsonObject(json, "recipe");
        byte[] raw = Preparation.RAW_JSON_BYTES.isBound() ? Preparation.RAW_JSON_BYTES.get() : null;
        return new PendingFile(object, raw);
    }

    public static void load() {
        Obj2ObjMap<ContextKey, JsonContext> contexts = Obj2ObjMap.create();
        @SuppressWarnings("unchecked") List<Deposit<Recipe>> prepared = (List<Deposit<Recipe>>) StrataSystem.pipeline()
                .prepareNow(List.of(RECIPES))
                .get(RECIPES);
        if (prepared == null) {
            throw new IllegalStateException("Strata category '" + RECIPES + "' failed to prepare");
        }
        List<Deposit<Recipe>> evaluated = evaluate(prepared, contexts, new ArrayList<>());
        boolean first = state.installed.isEmpty();
        if (first) {
            vanilla = vanilla(evaluated);
            state.installed = List.copyOf(vanilla.values());
            for (Recipe recipe : state.installed) {
                if (recipe.jsonBytes() == null && recipe.built() != null) {
                    state.code.put(recipe.id(), recipe.built());
                }
            }
        }
        capture();
        recordFiles(evaluated);
        if (first) {
            head = state.installed.stream().map(Recipe::id).toList();
        }
        List<Recipe> built = build(merge(files), new ArrayList<>(), contexts);
        install(frozen == null ? built : UnifiedRecipes.apply(built, true, true), null);
    }

    public static void settle() {
        Map<Namespaced, Recipe> loaded = installedById();
        capture();
        int last = state.installed.size();
        while (last > 0 && !loaded.containsKey(state.installed.get(last - 1).id())) {
            last--;
        }
        head = state.installed.subList(0, last).stream().map(Recipe::id).toList();
        List<Recipe> built = UnifiedRecipes.apply(build(merge(files), new ArrayList<>(), Obj2ObjMap.create()), true,
                true);
        if (!sameInstances(built, state.installed)) {
            install(built, null);
        }
        Obj2ObjMap<Namespaced, Recipe> originals = Obj2ObjMap.create(vanilla.size());
        originals.putAll(vanilla);
        for (Recipe recipe : loaded.values()) {
            if (recipe.jsonBytes() != null) {
                originals.putIfAbsent(recipe.id(), recipe);
            }
        }
        vanilla = originals.asMap();
        frozen = state.copy();
        UnifiedRecipes.freeze();
        announced = rebuilds;
    }

    public static boolean namingFromData() {
        return DATA_NAMES.isBound();
    }

    public static void reverted() {
        State settled = frozen;
        if (settled != null) {
            if (!sameInstances(state.installed, settled.installed)) {
                rebuilds++;
            }
            state = settled.copy();
            UnifiedRecipes.revert();
        }
    }

    private static void capture() {
        int changed = capture(registered());
        if (changed > 0) {
            CleanroomLog.strata()
                    .info("[recipes] Keeping {} change(s) code made to the registry outside Strata", changed);
        }
    }

    static int capture(Map<Namespaced, IRecipe> registered) {
        ObjSet<Namespaced> filed = ObjSet.create(files.size());
        files.forEach(file -> filed.add(file.id()));
        Map<Namespaced, Recipe> before = installedById();
        List<Recipe> now = new ArrayList<>(registered.size());
        int changed = 0;
        for (Map.Entry<Namespaced, IRecipe> entry : registered.entrySet()) {
            Namespaced id = entry.getKey();
            Recipe was = before.remove(id);
            if (was != null && was.built() == entry.getValue()) {
                now.add(was);
                continue;
            }
            if ((was == null ? filed.contains(id) : was.jsonBytes() != null) || state.edits.containsKey(id)) {
                state.edits.put(id, entry.getValue());
            } else {
                state.code.put(id, entry.getValue());
            }
            now.add(Recipe.code(id, entry.getValue()));
            changed++;
        }
        for (Recipe was : before.values()) {
            if (was.jsonBytes() != null || state.edits.containsKey(was.id())) {
                state.edits.put(was.id(), null);
            } else {
                state.code.remove(was.id());
            }
            changed++;
        }
        state.installed = List.copyOf(now);
        return changed;
    }

    private static Map<Namespaced, Recipe> vanilla(List<Deposit<Recipe>> files) {
        Obj2ObjOrderedMap<Namespaced, Recipe> out = Obj2ObjMap.linked();
        for (IRecipe built : RegistryManager.VANILLA.<IRecipe>getRegistry(GameData.RECIPES)) {
            out.put(built.getRegistryName(), Recipe.code(built.getRegistryName(), built));
        }
        for (Deposit<Recipe> file : files) {
            if (file.source().band() == Stratum.Band.VANILLA && file.value() != null) {
                Recipe value = file.value();
                out.computeIfPresent(file.id(), (id, was) -> value.withBuilt(was.built()));
            }
        }
        return out.asMap();
    }

    private static List<Deposit<Recipe>> files(List<Deposit<IRecipe>> entries) {
        Obj2ObjMap<String, Optional<byte[]>> constants = Obj2ObjMap.create();
        List<Deposit<Recipe>> out = new ArrayList<>(entries.size());
        for (Deposit<IRecipe> entry : entries) {
            if (entry.value() instanceof PendingFile pending) {
                String namespace = entry.id().namespace();
                byte[] context = entry.source().legacy()
                        ? constants.computeIfAbsent(entry.source().name() + '/' + namespace, _ -> constants(
                                        entry.source(), namespace))
                                .orElse(null)
                        : null;
                byte[] jsonBytes = pending.rawBytes != null ? pending.rawBytes : JsonDialect.writeBytes(pending.json);
                out.add(new Deposit<>(entry.id(), entry.source(), new Recipe(entry.id(), jsonBytes, context, null)));
            } else {
                out.add(code(entry.id(), entry.source(), entry.value()));
            }
        }
        return out;
    }

    private static Deposit<Recipe> code(Namespaced id, Stratum source, @Nullable IRecipe recipe) {
        if (recipe != null && recipe.getRegistryName() == null) {
            recipe.setRegistryName(Deposit.location(id));
        }
        return new Deposit<>(id, source, recipe == null ? null : Recipe.code(id, recipe));
    }

    private static void recordFiles(List<Deposit<Recipe>> evaluated) {
        files = evaluated;
        Obj2ObjMap<Namespaced, IRecipe> code = Obj2ObjMap.create();
        Obj2ObjMap<Namespaced, IRecipe> edits = Obj2ObjMap.create();
        for (Deposit<Recipe> entry : evaluated) {
            Recipe recipe = entry.value();
            if (recipe == null || recipe.jsonBytes() != null || recipe.built() == null) {
                continue;
            }
            if (entry.source().band() == Stratum.Band.EDITS) {
                edits.put(entry.id(), recipe.built());
            } else if (entry.source().band() == Stratum.Band.CODE) {
                code.put(entry.id(), recipe.built());
            }
        }
        strataCode = code;
        strataEdits = edits;
    }

    private static Optional<byte[]> constants(Stratum stratum, String namespace) {
        String name = Discovery.legacyPath(namespace, "recipes") + "_constants.json";
        StratumIndex source = Objects.requireNonNull(stratum.source());
        try {
            if (!source.has(name)) {
                return Optional.empty();
            }
            byte[] bytes = source.read(name);
            JsonDialect.parse(bytes, () -> name + " of '" + stratum.name() + "'").getAsJsonArray();
            return Optional.of(bytes);
        } catch (Exception e) {
            CleanroomLog.strata().error("[recipes] Couldn't read {} from '{}': {}", name, stratum.name(), e.toString());
            return Optional.empty();
        }
    }

    static Map<Namespaced, List<Deposit<Recipe>>> merge(List<Deposit<Recipe>> files) {
        List<Deposit<Recipe>> layered = new ArrayList<>(state.code.size() + files.size() + state.edits.size());
        state.code.forEach((id, recipe) -> layered.add(code(id, REGISTRY, recipe)));
        int top = 0;
        while (top < files.size() && files.get(top).source().band().compareTo(Stratum.Band.EDITS) < 0) {
            top++;
        }
        layered.addAll(files.subList(0, top));
        state.edits.forEach((id, recipe) -> layered.add(code(id, EDITS, recipe)));
        layered.addAll(files.subList(top, files.size()));
        Map<Namespaced, List<Deposit<Recipe>>> candidatesMap = StrataMerge.candidates("recipes", layered);
        Obj2ObjOrderedMap<Namespaced, List<Deposit<Recipe>>> merged = Obj2ObjMap.linked(candidatesMap.size());
        merged.putAll(candidatesMap);
        Obj2ObjOrderedMap<Namespaced, List<Deposit<Recipe>>> ordered = Obj2ObjMap.linked();
        Consumer<Namespaced> next = id -> {
            List<Deposit<Recipe>> candidates = merged.remove(id);
            if (candidates != null) {
                ordered.put(id, candidates);
            }
        };
        head.forEach(next);
        files.forEach(file -> next.accept(file.id()));
        ordered.putAll(merged);
        return ordered.asMap();
    }

    private static Recipes rebuild(List<Deposit<Recipe>> prepared) {
        Obj2ObjMap<ContextKey, JsonContext> contexts = Obj2ObjMap.create();
        List<Deposit<Recipe>> evaluated = evaluate(prepared, contexts, new ArrayList<>());
        capture();
        recordFiles(evaluated);
        List<Recipe> built = UnifiedRecipes.apply(build(merge(files), new ArrayList<>(), contexts), true, true);
        boolean changed = !sameInstances(built, state.installed);
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        List<EntityPlayerMP> players = server != null && server.getPlayerList() != null
                ? server.getPlayerList().getPlayers()
                : List.of();
        if (changed) {
            Obj2ObjMap<EntityPlayerMP, NBTTagCompound> books = Obj2ObjMap.create();
            for (EntityPlayerMP player : players) {
                books.put(player, player.getRecipeBook().write());
            }
            install(built, null);
            books.forEach((player, book) -> {
                try {
                    RecipeBookServer remapped = new RecipeBookServer();
                    remapped.read(book);
                    player.getRecipeBook().copyFrom(remapped);
                    player.getRecipeBook().unresolved.clear();
                    player.getRecipeBook().unresolved.addAll(remapped.unresolved);
                } catch (RuntimeException e) {
                    CleanroomLog.strata()
                            .error("Failed to carry {}'s recipe book over to the reloaded recipes", player.getName(),
                                    e);
                }
            });
            serverRebuilt = true;
        }
        for (EntityPlayerMP player : players) {
            try {
                for (Slot slot : player.openContainer.inventorySlots) {
                    if (slot.inventory instanceof InventoryCrafting grid) {
                        player.openContainer.onCraftMatrixChanged(grid);
                        break;
                    }
                }
            } catch (RuntimeException e) {
                CleanroomLog.strata()
                        .error("Failed to refresh {}'s open crafting grid after the reload", player.getName(), e);
            }
        }
        ForgeRegistry<IRecipe> registry = registry();
        synchronized (registry) {
            List<Recipe> current = state.installed;
            Obj2IntMap<Namespaced> ids = Obj2IntMap.create(current.size());
            current.forEach(recipe -> ids.put(recipe.id(), registry.getID(recipe.built())));
            Recipes applied = RECIPES.applied();
            return applied != null
                    && sameInstances(applied.entries(), current)
                    && ids.forEachWhile((id, number) -> applied.numericIds().getOrDefault(id, -1) == number)
                    ? applied
                    : new Recipes(current, ids);
        }
    }

    static void announceServerRebuild() {
        if (!serverRebuilt) {
            return;
        }
        serverRebuilt = false;
        StrataPipeline.guarded("A RecipesRebuiltEvent listener threw on the server",
                () -> Events.post(new RecipesRebuiltEvent(Side.SERVER)));
    }

    private static void applied(Recipes recipes) {
        if (FMLCommonHandler.instance().getMinecraftServerInstance() == null) {
            capture();
            ForgeRegistry<IRecipe> registry = registry();
            List<Recipe> entries = withOwnCode(recipes.entries());
            if (!sameContent(entries, state.installed)
                    || !recipes.numericIds()
                            .forEachWhile((id, number) -> registry.getID(Deposit.location(id)) == number)) {
                install(UnifiedRecipes.apply(build(entries, true), false, true), recipes.numericIds());
            } else {
                List<Recipe> unified = UnifiedRecipes.apply(state.installed, false, true);
                if (!sameInstances(unified, state.installed)) {
                    install(unified, recipes.numericIds());
                }
            }
            recipes.bindBuilt(state.installed);
        }
        if (announced == rebuilds) {
            return;
        }
        announced = rebuilds;
        StrataPipeline.guarded("A RecipesRebuiltEvent listener threw on the client",
                () -> Events.post(new RecipesRebuiltEvent(Side.CLIENT)));
    }

    private static Recipes check(List<Deposit<Recipe>> prepared, List<String> problems) {
        return captured(() -> {
            LabelIndex<ItemStack> labels = Labels.ITEM.vein().checked();
            UnifyRules rules = Unification.RULES.checked();
            Unification unification = labels == null && rules == null
                    ? Unification.live()
                    : Unification.of(labels != null ? labels : Labels.ITEM.live(),
                            rules != null ? rules : Unification.RULES.live());
            Obj2ObjMap<ContextKey, JsonContext> contexts = Obj2ObjMap.create();
            List<Recipe> built = UnifiedRecipes.apply(build(merge(evaluate(prepared, contexts, problems)), problems,
                            contexts),
                    unification, true, false);
            DuplicateRecipes.report(built, problems);
            return new Recipes(built, Obj2IntMap.of());
        });
    }

    public static List<Deposit<?>> outside(Namespaced id) {
        return captured(() -> {
            List<Deposit<?>> out = new ArrayList<>(2);
            IRecipe added = state.code.get(id);
            if (added != null) {
                out.add(code(id, REGISTRY, added));
            }
            if (state.edits.containsKey(id)) {
                out.add(code(id, EDITS, state.edits.get(id)));
            }
            return out;
        });
    }

    private static <T> T captured(Supplier<T> read) {
        State live = state;
        state = live.copy();
        try {
            capture(registered());
            return read.get();
        } finally {
            state = live;
        }
    }

    static <T> T againstChecked(Supplier<T> check) {
        Recipes checked = RECIPES.checked();
        if (checked == null) {
            return check.get();
        }
        Obj2ObjMap<Namespaced, IRecipe> built = Obj2ObjMap.create(checked.entries().size());
        checked.entries().forEach(recipe -> {
            if (recipe.built() != null) {
                built.put(recipe.id(), recipe.built());
            }
        });
        return ScopedValue.where(CHECKED, built.asMap()).call(check::get);
    }

    /**
     * Reads the shared constants a file needs, while its stratum is still open.
     */
    @SuppressWarnings("unchecked")
    public static Deposit<?> withConstants(Deposit<?> entry) {
        return files(List.of((Deposit<IRecipe>) entry)).getFirst();
    }

    /**
     * Tests an entry of {@link #withConstants} as a load would, down to building the recipe.
     *
     * @return null when its conditions fail
     */
    @SuppressWarnings("unchecked")
    public static @Nullable Deposit<?> evaluate(Deposit<?> entry) {
        Deposit<Recipe> file = evaluateAlone((Deposit<Recipe>) entry);
        Recipe recipe = file == null ? null : file.value();
        if (recipe != null && recipe.jsonBytes() != null) {
            building(() -> parse(recipe, recipe.parseJson(), Obj2ObjMap.create()));
        }
        return file;
    }

    public static @Nullable JsonObject json(Deposit<?> entry) {
        return entry.value() instanceof Recipe recipe && recipe.jsonBytes() != null ? recipe.parseJson() : null;
    }

    /**
     * @param conditions a document that holds nothing but conditions
     */
    public static boolean holds(Deposit<?> entry, JsonObject conditions) {
        return entry.value() instanceof Recipe recipe
                && evaluateAlone(new Deposit<>(entry.id(), entry.source(), new Recipe(entry.id(),
                                        JsonDialect.writeBytes(conditions), recipe.constantsBytes(), null)))
                        != null;
    }

    private static @Nullable Deposit<Recipe> evaluateAlone(Deposit<Recipe> file) {
        ModContainer active = ForgeLifecycle.current().dispatching();
        try {
            return evaluate(file, Obj2ObjMap.create());
        } finally {
            ForgeLifecycle.current().setActive(active);
        }
    }

    static List<Deposit<Recipe>> evaluate(List<Deposit<Recipe>> files, Obj2ObjMap<ContextKey, JsonContext> contexts,
            List<String> problems) {
        List<Deposit<Recipe>> out = new ArrayList<>(files.size());
        keepingMod(() -> {
            for (Deposit<Recipe> file : files) {
                try {
                    Deposit<Recipe> evaluated = evaluate(file, contexts);
                    if (evaluated != null) {
                        out.add(evaluated);
                    }
                } catch (RuntimeException e) {
                    Reported.skip("recipes", file.id(), file.source(), e, problems);
                }
            }
        });
        return out;
    }

    private static @Nullable Deposit<Recipe> evaluate(Deposit<Recipe> file,
            Obj2ObjMap<ContextKey, JsonContext> contexts) {
        Recipe recipe = file.value();
        if (recipe == null || recipe.jsonBytes() == null || !file.source().legacy()) {
            return file;
        }
        JsonObject json = recipe.parseJson();
        if (!LegacyConditions.inKind("recipes", () -> CraftingHelper.processConditions(json, Conditions.MEMBER, context(
                                recipe, contexts)))) {
            return null;
        }
        return Preparation.removes(json) ? Deposit.removal(file.id(), file.source()) : file;
    }

    static boolean sameContent(List<Recipe> a, List<Recipe> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            Recipe l = a.get(i);
            Recipe r = b.get(i);
            if (!l.id().equals(r.id()) || !sameDocument(l, r)) {
                return false;
            }
        }
        return true;
    }

    static boolean sameInstances(List<Recipe> a, List<Recipe> b) {
        if (!sameContent(a, b)) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).built() != b.get(i).built()) {
                return false;
            }
        }
        return true;
    }

    static List<Recipe> build(List<Recipe> recipes, boolean placeholders) {
        Map<Namespaced, Recipe> previous = installedById();
        Obj2ObjMap<ContextKey, JsonContext> contexts = Obj2ObjMap.create();
        List<Recipe> out = new ArrayList<>(recipes.size());
        building(() -> {
            Obj2ObjMap<Recipe, Object> parsed = parseAll(recipes, previous, contexts);
            for (Recipe recipe : recipes) {
                IRecipe built = null;
                try {
                    built = built(recipe, previous, contexts, parsed);
                } catch (RuntimeException e) {
                    CleanroomLog.strata().error("[recipes] Couldn't build {}: {}", recipe.id(), e.toString());
                }
                if (built == null && placeholders) {
                    built = new Placeholder().setRegistryName(Deposit.location(recipe.id()));
                }
                if (built != null) {
                    out.add(recipe.withBuilt(built));
                }
            }
        });
        return out;
    }

    private static List<Recipe> build(Map<Namespaced, List<Deposit<Recipe>>> merged, List<String> problems,
            Obj2ObjMap<ContextKey, JsonContext> contexts) {
        Map<Namespaced, Recipe> previous = installedById();
        List<Recipe> out = new ArrayList<>(merged.size());
        building(() -> {
            List<Recipe> tops = new ArrayList<>(merged.size());
            merged.values().forEach(candidates -> tops.add(candidates.getLast().value()));
            Obj2ObjMap<Recipe, Object> parsed = parseAll(tops, previous, contexts);
            StrataMerge.overriding("recipes", merged,
                    entry -> {
                        Recipe recipe = entry.value();
                        return recipe.withBuilt(built(recipe, previous, contexts, parsed));
                    },
                    problems).byId().values().forEach(recipe -> out.add(recipe.value()));
        });
        return out;
    }

    private static void building(Runnable build) {
        keepingMod(() -> bound(build));
    }

    /**
     * Runs what goes through {@link #context}, which switches the active mod for each recipe.
     */
    private static void keepingMod(Runnable body) {
        ForgeLifecycle lifecycle = ForgeLifecycle.current();
        lifecycle.runAs(lifecycle.dispatching(), body);
    }

    private static void bound(Runnable build) {
        ScopedValue.where(DATA_NAMES, true).run(() -> LegacyConditions.inKind("recipes", () -> {
            build.run();
            return null;
        }));
    }

    private static Obj2ObjMap<Recipe, Object> parseAll(List<Recipe> recipes, Map<Namespaced, Recipe> previous,
            Obj2ObjMap<ContextKey, JsonContext> contexts) {
        Obj2ObjMap<Recipe, Object> parsed = Obj2ObjMap.identity(recipes.size());
        List<Recipe> pooled = new ArrayList<>();
        List<JsonObject> pooledJson = new ArrayList<>();
        List<Recipe> serial = new ArrayList<>();
        for (Recipe recipe : recipes) {
            if (recipe.built() != null || recipe.jsonBytes() == null || unchanged(recipe, previous) != null) {
                continue;
            }
            if (recipe.constantsBytes() != null) {
                try {
                    context(recipe, contexts);
                } catch (RuntimeException | Error e) {
                    parsed.put(recipe, e);
                    continue;
                }
            }
            JsonObject json = recipe.parseJson();
            if (forgeFactories(json, recipe.id().namespace())) {
                pooled.add(recipe);
                pooledJson.add(json);
            } else {
                serial.add(recipe);
            }
        }
        Object[] results = new Object[pooled.size()];
        AtomicInteger next = new AtomicInteger();
        Runnable parsePooled = () -> {
            for (int i = next.getAndIncrement(); i < results.length; i = next.getAndIncrement()) {
                results[i] = attempt(pooled.get(i), pooledJson.set(i, null), contexts);
            }
        };
        int threads = Parallelism.serial() ? 0 : Math.min(Parallelism.threads(), results.length / 64);
        if (threads == 0) {
            parsePooled.run();
            serial.forEach(recipe -> parsed.put(recipe, attempt(recipe, recipe.parseJson(), contexts)));
        } else {
            try (ExecutorService pool = Parallelism.pool("cleanroom-strata-recipes", threads)) {
                for (int i = 0; i < threads; i++) {
                    pool.execute(() -> bound(parsePooled));
                }
                serial.forEach(recipe -> parsed.put(recipe, attempt(recipe, recipe.parseJson(), contexts)));
                parsePooled.run();
            }
        }
        for (int i = 0; i < results.length; i++) {
            parsed.put(pooled.get(i), results[i]);
        }
        return parsed;
    }

    private static Object attempt(Recipe recipe, JsonObject json, Obj2ObjMap<ContextKey, JsonContext> contexts) {
        try {
            return parse(recipe, json, contexts);
        } catch (RuntimeException | Error e) {
            return e;
        }
    }

    static boolean forgeFactories(JsonElement json, String namespace) {
        if (json instanceof JsonArray array) {
            for (JsonElement element : array) {
                if (!forgeFactories(element, namespace)) {
                    return false;
                }
            }
        } else if (json instanceof JsonObject object) {
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                boolean forge = switch (entry.getKey()) {
                    case "nbt", "conditions" -> true;
                    case "type" -> {
                        if (!entry.getValue().isJsonPrimitive()) {
                            yield false;
                        }
                        String type = entry.getValue().getAsString();
                        yield type.startsWith("minecraft:")
                                || type.startsWith("forge:")
                                || type.equals("cleanroom:label")
                                || type.equals("crafting_shaped")
                                || type.equals("crafting_shapeless");
                    }
                    case "item" ->
                            !entry.getValue().isJsonPrimitive() || !eager(entry.getValue().getAsString(), namespace);
                    default -> forgeFactories(entry.getValue(), namespace);
                };
                if (!forge) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean eager(String name, String namespace) {
        Item item = Item.REGISTRY.getObject(new ResourceLocation(name.indexOf(':') < 0
                        ? namespace + ':' + name
                        : name));
        return item != null && StackCapabilities.eager(item.getClass());
    }

    private static Map<Namespaced, Recipe> installedById() {
        Obj2ObjOrderedMap<Namespaced, Recipe> previous = Obj2ObjMap.linked(state.installed.size());
        state.installed.forEach(recipe -> previous.put(recipe.id(), recipe));
        return previous.asMap();
    }

    private static @Nullable Recipe unchanged(Recipe recipe, Map<Namespaced, Recipe> previous) {
        Recipe was = previous.get(recipe.id());
        if (!sameDocument(recipe, was)) {
            was = vanilla.get(recipe.id());
        }
        return sameDocument(recipe, was) ? was : null;
    }

    private static boolean sameDocument(Recipe recipe, @Nullable Recipe other) {
        if (other == null) {
            return false;
        }
        if (recipe.jsonBytes() == null || other.jsonBytes() == null) {
            return recipe.jsonBytes() == other.jsonBytes() && recipe.built() == other.built();
        }
        if (Arrays.equals(recipe.jsonBytes(), other.jsonBytes())
                && Arrays.equals(recipe.constantsBytes(), other.constantsBytes())) {
            return true;
        }
        return sameJson(recipe.parseJson(), other.parseJson())
                && sameJson(recipe.parseConstants(), other.parseConstants());
    }

    static boolean sameJson(@Nullable JsonElement a, @Nullable JsonElement b) {
        if (a == b) {
            return true;
        }
        if (a instanceof JsonPrimitive l && b instanceof JsonPrimitive r) {
            return l.isNumber() && r.isNumber()
                    ? l.getAsNumber().toString().equals(r.getAsNumber().toString())
                    : l.equals(r);
        }
        if (a instanceof JsonArray l && b instanceof JsonArray r) {
            if (l.size() != r.size()) {
                return false;
            }
            for (int i = 0; i < l.size(); i++) {
                if (!sameJson(l.get(i), r.get(i))) {
                    return false;
                }
            }
            return true;
        }
        if (a instanceof JsonObject l && b instanceof JsonObject r) {
            if (l.size() != r.size()) {
                return false;
            }
            for (Map.Entry<String, JsonElement> entry : l.entrySet()) {
                if (!sameJson(entry.getValue(), r.get(entry.getKey()))) {
                    return false;
                }
            }
            return true;
        }
        return a != null && a.equals(b);
    }

    private static @Nullable IRecipe built(Recipe recipe, Map<Namespaced, Recipe> previous,
            Obj2ObjMap<ContextKey, JsonContext> contexts, Obj2ObjMap<Recipe, Object> parsed) {
        if (recipe.built() != null) {
            return recipe.built();
        }
        Object result = parsed.get(recipe);
        if (result == null) {
            // Nothing was parsed for an unchanged recipe, and comparing two documents may parse both
            Recipe was = unchanged(recipe, previous);
            if (was != null) {
                return was.built();
            }
            if (recipe.jsonBytes() == null) {
                return own(recipe.id());
            }
        }
        return switch (result) {
            case null -> parse(recipe, recipe.parseJson(), contexts);
            case RuntimeException e -> throw e;
            case Error e -> throw e;
            default -> (IRecipe) result;
        };
    }

    /**
     * Recipes made by code arrive from a server as an id alone. Gives each the instance this side has for it, or the
     * placeholder already installed when it has none.
     */
    private static List<Recipe> withOwnCode(List<Recipe> received) {
        Map<Namespaced, Recipe> previous = installedById();
        List<Recipe> out = new ArrayList<>(received.size());
        for (Recipe recipe : received) {
            if (recipe.jsonBytes() == null && recipe.built() == null) {
                IRecipe built = own(recipe.id());
                Recipe was = previous.get(recipe.id());
                if (built == null && was != null && was.built() instanceof Placeholder placeholder) {
                    built = placeholder;
                }
                if (built != null) {
                    recipe = recipe.withBuilt(built);
                }
            }
            out.add(recipe);
        }
        return out;
    }

    private static @Nullable IRecipe own(Namespaced id) {
        IRecipe recipe = strataEdits.get(id);
        if (recipe != null) {
            return recipe;
        }
        recipe = state.edits.get(id);
        if (recipe != null) {
            return recipe;
        }
        recipe = strataCode.get(id);
        return recipe != null ? recipe : state.code.get(id);
    }

    private static IRecipe parse(Recipe recipe, JsonObject json, Obj2ObjMap<ContextKey, JsonContext> contexts) {
        return CraftingHelper.getRecipe(json, context(recipe, contexts)).setRegistryName(Deposit.location(recipe.id()));
    }

    private static JsonContext context(Recipe recipe, Obj2ObjMap<ContextKey, JsonContext> contexts) {
        String modId = recipe.id().namespace();
        ModContainer mod = ModLoading.container(modId);
        ForgeLifecycle.current().setActive(mod != null ? mod : ModLoading.container("minecraft"));
        byte[] constantsBytes = recipe.constantsBytes();
        if (constantsBytes == null) {
            return new JsonContext(modId);
        }
        ContextKey key = new ContextKey(modId, constantsBytes);
        JsonContext context = contexts.get(key);
        if (context == null) {
            try {
                JsonArray array = recipe.parseConstants();
                context = new JsonContext(modId);
                context.loadConstants(CraftingHelper.GSON.fromJson(array, JsonObject[].class));
            } catch (RuntimeException e) {
                context = new BrokenConstants(modId, e);
            }
            contexts.put(key, context);
        }
        if (context instanceof BrokenConstants broken) {
            throw new JsonSyntaxException("Malformed _constants.json: " + broken.cause, broken.cause);
        }
        return context;
    }

    private static void install(List<Recipe> recipes, @Nullable Obj2IntMap<Namespaced> ids) {
        ForgeRegistry<IRecipe> registry = registry();
        List<IRecipe> built = recipes.stream().map(Recipe::built).toList();
        synchronized (registry) {
            boolean locked = registry.isLocked();
            try {
                registry.unfreeze();
                ForgeLifecycle.current()
                        .runAs(ModLoading.container("minecraft"), () -> registry.replaceAll(built,
                                        ids == null ? null : recipe -> ids.get(recipe.getRegistryName())));
            } finally {
                if (locked) {
                    registry.freeze();
                }
            }
            state.installed = List.copyOf(recipes);
            rebuilds++;
        }
    }

    private static Map<Namespaced, IRecipe> registered() {
        Obj2ObjOrderedMap<Namespaced, IRecipe> out = Obj2ObjMap.linked();
        for (IRecipe recipe : ForgeRegistries.RECIPES.getValuesCollection()) {
            out.put(recipe.getRegistryName(), recipe);
        }
        return out.asMap();
    }

    private static ForgeRegistry<IRecipe> registry() {
        return (ForgeRegistry<IRecipe>) ForgeRegistries.RECIPES;
    }

    /**
     * Published recipe state for {@link #RECIPES}.
     */
    public static final class Recipes implements Iterable<IRecipe> {

        public static final Recipes EMPTY = new Recipes(List.of(), Obj2IntMap.of());

        private final List<Recipe> entries;
        private final Obj2IntMap<Namespaced> numericIds;

        private volatile List<IRecipe> all;
        private volatile @Nullable Map<Namespaced, IRecipe> byId;

        Recipes(List<Recipe> entries, Obj2IntMap<Namespaced> numericIds) {
            this.entries = List.copyOf(entries);
            this.all = built(this.entries);
            this.numericIds = Obj2IntMap.copyOf(numericIds);
        }

        private static List<IRecipe> built(List<Recipe> entries) {
            return entries.stream().map(Recipe::built).filter(Objects::nonNull).toList();
        }

        public List<IRecipe> all() {
            return all;
        }

        @Override
        public Iterator<IRecipe> iterator() {
            return all.iterator();
        }

        public @Nullable IRecipe get(Namespaced id) {
            return byId().get(Identifier.of(id));
        }

        public Set<Namespaced> ids() {
            return Collections.unmodifiableSet(byId().keySet());
        }

        public int numericId(Namespaced id) {
            return numericIds.getOrDefault(Identifier.of(id), -1);
        }

        void bindBuilt(List<Recipe> built) {
            this.all = built(built);
            this.byId = null;
        }

        List<Recipe> entries() {
            return entries;
        }

        Obj2IntMap<Namespaced> numericIds() {
            return numericIds;
        }

        private Map<Namespaced, IRecipe> byId() {
            Map<Namespaced, IRecipe> map = byId;
            if (map == null) {
                Obj2ObjOrderedMap<Namespaced, IRecipe> built = Obj2ObjMap.linked(all.size());
                for (IRecipe recipe : all) {
                    built.put(recipe.getRegistryName(), recipe);
                }
                map = built.asMap();
                byId = map;
            }
            return map;
        }

    }

    /**
     * Internal representation of a recipe entry backed by compact UTF-8 bytes rather than a retained {@link JsonObject}.
     */
    record Recipe(Namespaced id,
            byte @Nullable [] jsonBytes,
            byte @Nullable [] constantsBytes,
            @Nullable IRecipe built) {

        static Recipe code(Namespaced id, @Nullable IRecipe built) {
            return new Recipe(id, null, null, built);
        }

        private static JsonElement parse(byte[] bytes) {
            try {
                return JsonDialect.parseFirst(bytes);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        Recipe withBuilt(@Nullable IRecipe next) {
            return next == built ? this : new Recipe(id, jsonBytes, constantsBytes, next);
        }

        JsonObject parseJson() {
            return parse(Objects.requireNonNull(jsonBytes, "code recipe has no JSON")).getAsJsonObject();
        }

        @Nullable
        JsonArray parseConstants() {
            return constantsBytes == null ? null : parse(constantsBytes).getAsJsonArray();
        }

    }

    static final class State {

        final Map<Namespaced, IRecipe> code;
        final Map<Namespaced, @Nullable IRecipe> edits;

        volatile List<Recipe> installed;

        State() {
            this(Map.of(), Map.of(), List.of());
        }

        State(Map<Namespaced, IRecipe> code, Map<Namespaced, @Nullable IRecipe> edits, List<Recipe> installed) {
            Obj2ObjOrderedMap<Namespaced, IRecipe> copy = Obj2ObjMap.linked(code.size());
            copy.putAll(code);
            this.code = copy.asMap();
            this.edits = new LinkedHashMap<>(edits);
            this.installed = installed;
        }

        State copy() {
            return new State(code, edits, installed);
        }

    }

    private static final class PendingFile extends Placeholder {

        final JsonObject json;
        final byte @Nullable [] rawBytes;

        PendingFile(JsonObject json, byte @Nullable [] rawBytes) {
            this.json = json;
            this.rawBytes = rawBytes;
        }

    }

    private static final class BrokenConstants extends JsonContext {

        private final RuntimeException cause;

        BrokenConstants(String modId, RuntimeException cause) {
            super(modId);
            this.cause = cause;
        }

    }

    private record ContextKey(String modId, byte[] constants) {

        @Override
        public boolean equals(Object other) {
            return other instanceof ContextKey(String id, byte[] bytes) && constants == bytes && modId.equals(id);
        }

        @Override
        public int hashCode() {
            return 31 * modId.hashCode() + System.identityHashCode(constants);
        }

    }

    static class Placeholder extends net.minecraftforge.registries.IForgeRegistryEntry.Impl<IRecipe>
            implements IRecipe {

        @Override
        public boolean matches(InventoryCrafting inv, World world) {
            return false;
        }

        @Override
        public ItemStack getCraftingResult(InventoryCrafting inv) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean canFit(int width, int height) {
            return false;
        }

        @Override
        public ItemStack getRecipeOutput() {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean isDynamic() {
            return true;
        }

    }

}
