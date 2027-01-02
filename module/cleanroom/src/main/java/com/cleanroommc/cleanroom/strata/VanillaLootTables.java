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

import com.cleanroommc.cleanroom.strata.dialect.DirectJson;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.common.cache.LoadingCache;
import com.google.gson.JsonObject;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.storage.loot.LootPool;
import net.minecraft.world.storage.loot.LootTable;
import net.minecraft.world.storage.loot.LootTableList;
import net.minecraft.world.storage.loot.LootTableManager;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.fml.relauncher.Side;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Loot tables as a server DATA category.
 */
public final class VanillaLootTables {

    private static final DirectJson DIRECT_JSON = DirectJson.of(LootTableManager.GSON_INSTANCE);

    public static final Vein<JsonObject, LootTables> LOOT_TABLES = Vein
            .server("loot_tables", Decoder.json(json -> JsonUtils.getJsonObject(json, "loot table")))
            .legacyAssets()
            .legacyWorld()
            .merge(VanillaLootTables::named)
            .finish(files -> postEvents(parseAll(files)))
            .empty(new LootTables(Map.of(), Map.of()))
            .check((files, problems) -> {
                problems.addAll(parseAll(files).problems());
                return null;
            })
            .build();

    private VanillaLootTables() { }

    public static @Nullable LootTable get(Namespaced id) {
        if (LOOT_TABLES.applied() == null) {
            return null;
        }
        Identifier key = Identifier.of(id);
        LootTables loaded = LOOT_TABLES.live(Side.SERVER);
        LootTable table = loaded.tables().get(key);
        return table != null ? table : loaded.late(key);
    }

    /**
     * @param registered a manager's own tables, where mods put theirs. They answer for an id Strata has no table for, and
     *                   load every table until Strata has
     */
    public static LootTable get(ResourceLocation id, LoadingCache<ResourceLocation, LootTable> registered) {
        LootTable table = get(id);
        if (table == null) {
            return registered.getUnchecked(id);
        }
        LootTable put = table == LootTable.EMPTY_LOOT_TABLE ? registered.getIfPresent(id) : null;
        return put == null ? table : put;
    }

    private static List<Deposit<JsonObject>> named(List<Deposit<JsonObject>> entries) {
        List<Deposit<JsonObject>> named = new ArrayList<>(entries.size());
        for (Deposit<JsonObject> entry : entries) {
            if (entry.id().path().contains(".")) {
                CleanroomLog.strata().debug("Invalid loot table name '{}' (can't contain periods)", entry.id());
            } else {
                named.add(entry);
            }
        }
        return named;
    }

    static Parsed parseAll(List<Deposit<JsonObject>> files) {
        List<String> problems = new ArrayList<>();
        Overrides<LootTable> merged = StrataMerge.overriding("loot_tables", StrataMerge.candidates("loot_tables",
                        files),
                VanillaLootTables::parse, problems);
        Obj2ObjMap<Namespaced, Namespaced> registered = Obj2ObjMap.create();
        LootTableList.getAll().forEach(id -> registered.put(id, id));
        Obj2ObjMap<Namespaced, LootTable> tables = Obj2ObjMap.create();
        ObjOrderedSet<Namespaced> open = ObjSet.linked();
        merged.byId().forEach((id, table) -> {
            if (custom(table.source())) {
                table.value().freeze();
            } else {
                open.add(registered.getOrDefault(id, id));
            }
            tables.put(id, table.value());
        });
        Obj2ObjMap<Namespaced, Deposit<JsonObject>> broken = Obj2ObjMap.create();
        files.forEach(file -> {
            if (file.value() == null) {
                broken.remove(file.id());
            } else if (!tables.containsKey(file.id())) {
                broken.put(file.id(), new Deposit<>(registered.getOrDefault(file.id(), file.id()), file.source(),
                                file.value()));
            }
        });
        ObjSet<Namespaced> named = ObjSet.create();
        files.forEach(file -> named.add(file.id()));
        LootTableList.getAll()
                .stream()
                .filter(id -> !named.contains(id) && !id.equals(LootTableList.EMPTY))
                .sorted()
                .forEach(id -> {
                    tables.put(id, new LootTable(new LootPool[0]));
                    open.add(id);
                });
        return new Parsed(tables.asMap(), open.asSet(), broken.asMap(), problems);
    }

    private static LootTable parse(Deposit<JsonObject> file) {
        return ForgeHooks.parseLootTable(Deposit.location(file.id()), custom(file.source()),
                () -> DIRECT_JSON.deserialize(file.value(), LootTable.class));
    }

    private static boolean custom(Stratum source) {
        return source.isPack();
    }

    private static LootTables postEvents(Parsed prepared) {
        FinishingManager manager = new FinishingManager(prepared);
        prepared.open().forEach(id -> manager.getLootTableFromLocation(Deposit.location(id)));
        return new LootTables(manager.finished(), prepared.broken());
    }

    private static final class FinishingManager extends LootTableManager {

        private final Obj2ObjMap<Namespaced, LootTable> tables;
        private final ObjSet<Namespaced> open;

        FinishingManager(Parsed prepared) {
            super(null);
            tables = Obj2ObjMap.create(prepared.tables().size());
            tables.putAll(prepared.tables());
            open = ObjSet.create(prepared.open().size());
            open.asSet().addAll(prepared.open());
        }

        @Override
        public LootTable getLootTableFromLocation(ResourceLocation id) {
            LootTable put = registeredLootTables.getIfPresent(id);
            if (put != null) {
                return put;
            }
            if (open.remove(id)) {
                LootTable table = ForgeEventFactory.loadLootTable(id, tables.get(id), this);
                if (table == null) {
                    table = LootTable.EMPTY_LOOT_TABLE;
                }
                table.freeze();
                tables.put(id, table);
            }
            return tables.getOrDefault(id, LootTable.EMPTY_LOOT_TABLE);
        }

        @Override
        public void reloadLootTables() { }

        /**
         * With the tables mods put straight into the manager during an event, as Placebo does.
         */
        Map<Namespaced, LootTable> finished() {
            tables.putAll(registeredLootTables.asMap());
            return tables.asMap();
        }

    }

    public static final class LootTables {

        private final Obj2ObjMap<Namespaced, LootTable> tables;
        private final Obj2ObjMap<Namespaced, Deposit<JsonObject>> broken;
        private final ObjSet<Namespaced> loading = ObjSet.create();

        LootTables(Map<Namespaced, LootTable> tables, Map<Namespaced, Deposit<JsonObject>> broken) {
            this.tables = Obj2ObjMap.concurrent();
            this.tables.putAll(tables);
            this.broken = Obj2ObjMap.concurrent();
            this.broken.putAll(broken);
        }

        public Map<Namespaced, LootTable> tables() {
            return Collections.unmodifiableMap(tables.asMap());
        }

        private LootTable late(Namespaced id) {
            if (!broken.containsKey(id)) {
                return tables.getOrDefault(id, LootTable.EMPTY_LOOT_TABLE);
            }
            synchronized (this) {
                LootTable existing = tables.get(id);
                if (existing != null) {
                    return existing;
                }
                Deposit<JsonObject> file = broken.get(id);
                if (file == null || !loading.add(id)) {
                    return LootTable.EMPTY_LOOT_TABLE;
                }
                try {
                    LootTable table;
                    try {
                        table = parse(file);
                    } catch (RuntimeException e) {
                        broken.asMap().remove(id, file);
                        return LootTable.EMPTY_LOOT_TABLE;
                    }
                    if (!custom(file.source())) {
                        table = ForgeEventFactory.loadLootTable(Deposit.location(file.id()), table, new LiveManager());
                    }
                    if (table == null) {
                        table = LootTable.EMPTY_LOOT_TABLE;
                    }
                    table.freeze();
                    tables.put(id, table);
                    broken.asMap().remove(id, file);
                    CleanroomLog.strata()
                            .info("[loot_tables] {} from '{}' parses now, on its first use", id, file.source().name());
                    return table;
                } finally {
                    loading.remove(id);
                }
            }
        }

    }

    private static final class LiveManager extends LootTableManager {

        LiveManager() {
            super(null);
        }

        @Override
        public LootTable getLootTableFromLocation(ResourceLocation id) {
            LootTable table = get(id);
            return table == null ? LootTable.EMPTY_LOOT_TABLE : table;
        }

        @Override
        public void reloadLootTables() { }

    }

    record Parsed(Map<Namespaced, LootTable> tables,
            Set<Namespaced> open,
            Map<Namespaced, Deposit<JsonObject>> broken,
            List<String> problems) { }

}
