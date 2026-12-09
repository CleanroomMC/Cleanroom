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

import com.cleanroommc.cleanroom.compatibility.BNBGamingCoreModule;
import com.cleanroommc.cleanroom.strata.condition.Conditions;
import com.cleanroommc.cleanroom.strata.condition.LegacyConditions;
import com.cleanroommc.cleanroom.strata.dialect.DirectJson;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.queue.objs.ObjSequence;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.jspecify.annotations.Nullable;

import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementManager;
import net.minecraft.util.JsonUtils;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.JsonContext;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Advancements as a server DATA category.
 */
public final class VanillaAdvancements {

    private static final DirectJson DIRECT_JSON = DirectJson.of(AdvancementManager.GSON);

    public static final Vein<JsonObject, Advancements> ADVANCEMENTS = Vein
            .server("advancements", Decoder.json(json -> JsonUtils.getJsonObject(json, "advancement"))
                            .ownLegacyConditions())
            .legacyAssets()
            .legacyWorld()
            .after(VanillaRecipes.RECIPES)
            .finish(VanillaAdvancements::merge)
            .empty(Advancements.EMPTY)
            .check((files, problems) -> {
                problems.addAll(VanillaRecipes.againstChecked(() -> merge(files).problems()));
                return null;
            })
            .build();

    private VanillaAdvancements() { }

    /**
     * The advancements {@code AdvancementManager} links.
     */
    public static Map<ResourceLocation, Advancement.Builder> load(
            Supplier<Map<ResourceLocation, Advancement.Builder>> custom,
            Consumer<Map<ResourceLocation, Advancement.Builder>> builtIn, Runnable errored) {
        if (ADVANCEMENTS.applied() == null) {
            Map<ResourceLocation, Advancement.Builder> map = custom.get();
            builtIn.accept(map);
            if (ForgeHooks.loadAdvancements(map)) {
                errored.run();
            }
            return map;
        }
        Advancements merged = ADVANCEMENTS.live(Side.SERVER);
        if (!merged.problems().isEmpty()) {
            errored.run();
        }
        Obj2ObjMap<ResourceLocation, Advancement.Builder> out = Obj2ObjMap.create(merged.advancements().size());
        merged.advancements().forEach((key, file) -> {
            ResourceLocation id = Deposit.location(key);
            JsonElement json = merged.vanilla().contains(id) ? BNBGamingCoreModule.aboutToLoad(id, file) : file;
            if (json == null) {
                return;
            }
            try {
                out.put(id, DIRECT_JSON.deserialize(json, Advancement.Builder.class));
            } catch (JsonParseException | IllegalArgumentException e) {
                CleanroomLog.strata().error("Couldn't load advancement {}: {}", id, e.getMessage());
            }
        });
        return out.asMap();
    }

    private static Advancements merge(List<Deposit<JsonObject>> files) {
        List<String> problems = new ArrayList<>();
        List<Deposit<JsonObject>> evaluated = new ArrayList<>(files.size());
        for (Deposit<JsonObject> file : files) {
            try {
                Deposit<JsonObject> entry = evaluate(file);
                if (entry != null) {
                    evaluated.add(entry);
                }
            } catch (RuntimeException e) {
                skip(file, e, problems);
            }
        }
        Map<Namespaced, List<Deposit<JsonObject>>> parsed = Obj2ObjMap.<Namespaced, List<Deposit<JsonObject>>>linked()
                .asMap();
        StrataMerge.candidates("advancements", evaluated).forEach((id, candidates) -> {
            List<Deposit<JsonObject>> valid = new ArrayList<>(candidates.size());
            for (Deposit<JsonObject> candidate : candidates) {
                try {
                    DIRECT_JSON.deserialize(candidate.value(), Advancement.Builder.class);
                    valid.add(candidate);
                } catch (RuntimeException e) {
                    skip(candidate, e, problems);
                }
            }
            if (!valid.isEmpty()) {
                parsed.put(id, valid);
            }
        });
        link(parsed, problems);
        Overrides<JsonObject> merged = StrataMerge.overriding("advancements", parsed, Deposit::value, problems);
        ObjSet<Namespaced> vanilla = ObjSet.create();
        merged.byId().forEach((id, advancement) -> {
            if (advancement.source().band() == Stratum.Band.VANILLA) {
                vanilla.add(id);
            }
        });
        return new Advancements(merged.values().asMap(), vanilla.asSet(), problems);
    }

    /**
     * Links each advancement to its parent.
     * When the parent is missing or part of a cycle, the next lower candidate is used.
     */
    private static void link(Map<Namespaced, List<Deposit<JsonObject>>> candidates, List<String> problems) {
        while (true) {
            Obj2ObjMap<Namespaced, Namespaced> parents = Obj2ObjMap.create(candidates.size());
            Obj2ObjMultimap<Namespaced, Namespaced> children = Obj2ObjMultimap.list();
            ObjSequence<Namespaced> ready = ObjSequence.create();
            for (Map.Entry<Namespaced, List<Deposit<JsonObject>>> entry : candidates.entrySet()) {
                Namespaced id = entry.getKey();
                Namespaced parent = parent(entry.getValue().getLast());
                if (parent == null) {
                    ready.addLast(id);
                } else {
                    parents.put(id, parent);
                    children.put(parent, id);
                }
            }
            ObjSet<Namespaced> linked = ObjSet.create(candidates.size());
            while (!ready.isEmpty()) {
                Namespaced id = ready.removeFirst();
                if (linked.add(id)) {
                    children.get(id).forEach(ready::addLast);
                }
            }
            if (linked.size() == candidates.size()) {
                break;
            }
            List<Namespaced> orphans = new ArrayList<>();
            Obj2ObjMap<Namespaced, Namespaced> stuck = Obj2ObjMap.create();
            parents.forEach((id, parent) -> {
                if (!linked.contains(id)) {
                    stuck.put(id, parent);
                }
            });
            stuck.forEach((id, parent) -> {
                if (!stuck.containsKey(parent)) {
                    orphans.add(id);
                }
            });
            boolean cycle = orphans.isEmpty();
            List<Namespaced> demoted = orphans;
            if (cycle) {
                demoted = cycleMembers(stuck);
                List<Namespaced> fallbacks = new ArrayList<>();
                for (Namespaced id : demoted) {
                    if (candidates.get(id).size() > 1) {
                        fallbacks.add(id);
                    }
                }
                if (!fallbacks.isEmpty()) {
                    demoted = fallbacks;
                }
            }
            for (Namespaced id : demoted) {
                Deposit<JsonObject> entry = candidates.get(id).removeLast();
                String reason = cycle ? "its parents form a cycle" : "its parent " + stuck.get(id) + " is missing";
                skip(entry, reason, problems);
            }
            candidates.values().removeIf(List::isEmpty);
        }
    }

    /**
     * Finds the members of dependency cycles.
     */
    private static List<Namespaced> cycleMembers(Obj2ObjMap<Namespaced, Namespaced> next) {
        Obj2IntMap<Namespaced> state = Obj2IntMap.create(next.size());
        List<Namespaced> inCycle = new ArrayList<>();
        int stamp = 1;
        for (Namespaced start : next.asMap().keySet()) {
            if (state.getOrDefault(start, 0) != 0) {
                continue;
            }
            int run = stamp++;
            Namespaced at = start;
            while (at != null && state.getOrDefault(at, 0) == 0) {
                state.put(at, run);
                at = next.get(at);
            }
            if (at != null && state.getOrDefault(at, 0) == run) {
                Namespaced member = at;
                do {
                    inCycle.add(member);
                    member = next.get(member);
                } while (!member.equals(at));
            }
        }
        return inCycle;
    }

    private static @Nullable Namespaced parent(Deposit<JsonObject> advancement) {
        JsonObject json = Objects.requireNonNull(advancement.value());
        return json.has("parent") ? Identifier.parse(JsonUtils.getString(json, "parent")) : null;
    }

    private static void skip(Deposit<JsonObject> file, Object reason, List<String> problems) {
        Reported.skip("advancements", file.id(), file.source(), reason, problems);
    }

    public static @Nullable Deposit<JsonObject> evaluate(Deposit<JsonObject> file) {
        JsonObject json = file.value();
        if (json == null || !file.source().legacy()) {
            return file;
        }
        JsonContext context = new JsonContext(file.id().namespace());
        if (!LegacyConditions.inKind("advancements", () -> CraftingHelper.processConditions(json, Conditions.MEMBER,
                        context))) {
            return null;
        }
        return Preparation.removes(json) ? Deposit.removal(file.id(), file.source()) : file;
    }

    public record Advancements(Map<Namespaced, JsonObject> advancements,
            Set<Namespaced> vanilla,
            List<String> problems) {

        public static final Advancements EMPTY = new Advancements(Map.of(), Set.of(), List.of());

        public Advancements {
            advancements = Map.copyOf(advancements);
            vanilla = Set.copyOf(vanilla);
            problems = List.copyOf(problems);
        }

    }

}
