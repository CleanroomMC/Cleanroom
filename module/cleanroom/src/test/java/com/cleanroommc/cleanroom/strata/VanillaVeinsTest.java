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

import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.Sample;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.source.StratumIndex;
import com.cleanroommc.cleanroom.util.Namespaced;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.cache.LoadingCache;
import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonSerializationContext;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.init.Bootstrap;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.storage.loot.LootContext;
import net.minecraft.world.storage.loot.LootEntry;
import net.minecraft.world.storage.loot.LootPool;
import net.minecraft.world.storage.loot.LootTable;
import net.minecraft.world.storage.loot.LootTableList;
import net.minecraft.world.storage.loot.LootTableManager;
import net.minecraft.world.storage.loot.RandomValueRange;
import net.minecraft.world.storage.loot.conditions.LootCondition;
import net.minecraft.world.storage.loot.functions.LootFunction;
import net.minecraft.world.storage.loot.functions.LootFunctionManager;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.event.LootTableLoadEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static com.cleanroommc.cleanroom.strata.StrataFixture.bake;
import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.entry;

class VanillaVeinsTest {

    private static final String NAMED = "{\"pools\": [{\"name\": \"main\", \"rolls\": 1, \"entries\": []}]}";
    private static final String UNNAMED = "{\"pools\": [{\"rolls\": 1, \"entries\": []}, {\"rolls\": 1, \"entries\": "
            + "[]}]}";
    private static final ResourceLocation VANILLA_ID = new ResourceLocation("chests/a");
    private static final Stratum VANILLA = Stratum.vanilla(null);
    private static final Stratum MOD = Stratum.mod("kinds", Set.of("kinds"), null, true, Set.of());
    private static final Stratum LOW = pack("low", 2);
    private static final Stratum HIGH = pack("high", 3);
    private static final Vein<JsonObject, VanillaLootTables.LootTables> LOOT = VanillaLootTables.LOOT_TABLES;

    @TempDir Path dir;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static Stratum pack(String name, int index) {
        return Stratum.pack(Stratum.Band.STRATA_PACKS, name, null, false, index);
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("kinds", path);
    }

    private static Deposit<JsonObject> file(ResourceLocation id, Stratum source, String json) {
        return new Deposit<>(id, source, JsonParser.parseString(json).getAsJsonObject());
    }

    private static Deposit<JsonObject> advancement(String path, Stratum source, @Nullable String parent) {
        return file(id(path), source,
                "{" + (parent == null ? "" : "\"parent\": \"" + id(parent) + "\", ")
                        + "\"criteria\": {\"x\": {\"trigger\": \"minecraft:impossible\"}}}");
    }

    private static LootPool pool(String name) {
        return new LootPool(new LootEntry[0], new LootCondition[0], new RandomValueRange(1), new RandomValueRange(0),
                name);
    }

    private static LootTable unnamed() {
        return LootTableManager.GSON_INSTANCE.fromJson(UNNAMED, LootTable.class);
    }

    @Test
    void lootTablesOutsideModsAreCustomAndBrokenOnesGiveWay() {
        VanillaLootTables.Parsed parsed = VanillaLootTables.parseAll(List.of(file(VANILLA_ID, VANILLA, UNNAMED), file(
                        id("mod"), MOD, UNNAMED),
                file(id("code"), Stratum.code("kinds", false), NAMED), file(id("pack"), LOW, UNNAMED), file(id("both"),
                        MOD, NAMED),
                file(id("both"), HIGH, "{\"pools\": 1}")));
        assertThat(parsed.tables())
                .containsKeys(VANILLA_ID, id("code"), id("pack"), id("both"))
                .doesNotContainKey(id("mod"));
        assertThat(parsed.open()).contains(VANILLA_ID, id("code"), id("both")).doesNotContain(id("pack"));
        assertThat(parsed.tables().get(id("code")).isFrozen()).isFalse();
        assertThat(parsed.tables().get(id("pack")).isFrozen()).isTrue();
        assertThat(parsed.tables().get(VANILLA_ID).isFrozen()).isFalse();
        assertThat(parsed.problems()).hasSize(2);
        assertThat(parsed.broken()).containsOnlyKeys(id("mod"));
    }

    @Test
    void lootEventsRunFilesFirstAndSeedWhatOnlyCodeRegistered() {
        ResourceLocation later = LootTableList.register(id("later"));
        ResourceLocation earlier = LootTableList.register(id("earlier"));
        ResourceLocation removed = LootTableList.register(id("removed"));
        List<ResourceLocation> posted = new ArrayList<>();
        Map<Namespaced, LootTable> tables;
        EventSubscription listener = Events.on(LootTableLoadEvent.class).listen(event -> {
            if (event.getName().getNamespace().equals("kinds")) {
                posted.add(event.getName());
                event.getTable().addPool(pool("added"));
            }
        });
        try {
            tables = bake(LOOT, List.of(file(id("file"), MOD, NAMED), file(id("dotted.name"), MOD, NAMED), file(removed,
                                    MOD, NAMED),
                            Deposit.removal(removed, HIGH))).tables();
        } finally {
            listener.close();
        }
        assertThat(posted).startsWith(id("file")).containsSubsequence(earlier, later).doesNotContain(removed);
        assertThat(posted).anySatisfy(id -> assertThat(id).isSameAs(earlier));
        assertThat(tables).doesNotContainKeys(removed, id("dotted.name"), LootTableList.EMPTY);
        for (ResourceLocation id : List.of(id("file"), earlier, later)) {
            assertThat(tables.get(id).getPool("added")).isNotNull();
            assertThat(tables.get(id).isFrozen()).isTrue();
        }
    }

    /**
     * As Placebo does for Apotheosis.
     */
    @Test
    void aTableAListenerPutsIntoTheManagerIsKept() {
        ResourceLocation trigger = LootTableList.register(id("trigger"));
        ResourceLocation put = id("put");
        LootTable table = new LootTable(new LootPool[0]);
        ImagineBreaker breaker = Index.get();
        var cache = breaker.declaredField(LootTableManager.class, "registeredLootTables");
        List<LootTable> found = new ArrayList<>();
        Map<Namespaced, LootTable> tables;
        EventSubscription listener = Events.on(LootTableLoadEvent.class).listen(event -> {
            if (event.getName().equals(trigger)) {
                LootTableManager manager = event.getLootTableManager();
                ((LoadingCache<ResourceLocation, LootTable>) breaker.get(manager, cache)).put(put, table);
                found.add(manager.getLootTableFromLocation(put));
            }
        });
        try {
            tables = bake(LOOT, List.of()).tables();
        } finally {
            listener.close();
        }
        assertThat(found).containsExactly(table);
        assertThat(tables).containsEntry(put, table);
    }

    @Test
    void aListenerFindsOtherTablesWithTheirEventsDone() {
        ResourceLocation asked = LootTableList.register(id("z_asked"));
        ResourceLocation asks = LootTableList.register(id("a_asks"));
        List<ResourceLocation> posted = new ArrayList<>();
        List<Boolean> frozen = new ArrayList<>();
        EventSubscription listener = Events.on(LootTableLoadEvent.class).listen(event -> {
            posted.add(event.getName());
            if (event.getName().equals(asks)) {
                frozen.add(event.getLootTableManager().getLootTableFromLocation(asked).isFrozen());
            }
        });
        try {
            bake(LOOT, List.of());
        } finally {
            listener.close();
        }
        assertThat(frozen).containsExactly(true);
        assertThat(posted).containsSubsequence(asks, asked).containsOnlyOnce(asked);
    }

    @Test
    void aTableWhoseFunctionRegistersLateParsesOnItsFirstUse() {
        ResourceLocation function = id("late_function");
        Deposit<JsonObject> file = file(id("late"), MOD,
                """
                {"pools": [{"name": "main", "rolls": 1, "entries": [{"type": "item", "name": "minecraft:stick",
                 "weight": 1, "functions": [{"function": "%s"}]}]}]}""".formatted(function));
        ImagineBreaker breaker = Index.get();
        var late = breaker.declaredMethod(VanillaLootTables.LootTables.class, "late", Namespaced.class);
        VanillaLootTables.LootTables early = bake(LOOT, List.of(file));
        assertThat(breaker.invoke(early, late, file.id())).isSameAs(LootTable.EMPTY_LOOT_TABLE);
        assertThat(breaker.invoke(early, late, file.id())).isSameAs(LootTable.EMPTY_LOOT_TABLE);

        VanillaLootTables.LootTables tables = bake(LOOT, List.of(file));
        LootFunctionManager.registerFunction(new LateFunction(function));
        EventSubscription listener = Events.on(LootTableLoadEvent.class)
                .listen(event -> event.getTable().addPool(pool("added")));
        try {
            LootTable table = (LootTable) breaker.invoke(tables, late, file.id());
            assertThat(table.getPool("main")).isNotNull();
            assertThat(table.getPool("added")).isNotNull();
            assertThat(table.isFrozen()).isTrue();
            assertThat(breaker.invoke(tables, late, file.id())).isSameAs(table);
        } finally {
            listener.close();
        }
    }

    @Test
    void parsingInsideAParseKeepsTheOuterContext() {
        LootTable read = ForgeHooks.parseLootTable(new ResourceLocation("outer"), false, () -> {
            assertThatExceptionOfType(JsonParseException.class).isThrownBy(() -> ForgeHooks.parseLootTable(id("inner"),
                    false, VanillaVeinsTest::unnamed));
            return unnamed();
        });
        assertThat(read.getPool("main")).isNotNull();
        assertThat(read.getPool("pool1")).isNotNull();
        assertThatExceptionOfType(JsonParseException.class)
                .isThrownBy(VanillaVeinsTest::unnamed)
                .withMessageContaining("Invalid call stack");
    }

    @Test
    void advancementsThatCannotLinkGiveWay() {
        var vein = VanillaAdvancements.ADVANCEMENTS;
        VanillaAdvancements.Advancements baked = bake(vein, List.of(advancement("root", LOW, null), advancement(
                                "orphan", LOW, "root"),
                        advancement("orphan", HIGH, "missing"), advancement("cycle", LOW, "root"), advancement("cycle",
                                HIGH, "partner"),
                        advancement("partner", HIGH, "cycle"), advancement("lost", HIGH, "alone"), advancement("alone",
                                HIGH, "lost")));
        assertThat(baked.advancements()).containsOnlyKeys(id("root"), id("orphan"), id("cycle"), id("partner"));
        for (String fallen : List.of("orphan", "cycle")) {
            assertThat(baked.advancements().get(id(fallen)).get("parent").getAsString()).isEqualTo("kinds:root");
        }
        assertThat(baked.problems()).hasSize(4);
        assertThat(bake(vein, List.of(advancement("a", VANILLA, null), advancement("b", VANILLA, "a"), advancement("b",
                                        HIGH, "a"))).vanilla()).containsExactly(id("a"));
    }

    @Test
    void theServerReadsEnglishFromAssetsAndMergesPerLine() throws Exception {
        folder(dir, Map.of("mod/assets/kinds/lang/en_US.lang", "a=mod\nb=mod %d\nc=from_lang\nd=lang_base\n",
                        "mod/assets/kinds/lang/en_us.json",
                        "{\"c\": \"from_json %1$d %.2f\", \"remove\": \"Delete\", \"conditions\": \"Rules\"}",
                        "mod/assets/kinds/lang/fr_fr.lang", "a=fr\n", "pack/stratum.json", "{}",
                        "pack/assets/kinds/lang/en_us.lang", "#comment\na=pack\nc=pack_lang\n"));
        try (StratumIndex mod = StratumIndex.open(dir.resolve("mod")); StratumIndex pack = StratumIndex.open(
                dir.resolve("pack"))) {
            var lang = VanillaLang.LANG;
            List<Deposit<Map<String, String>>> entries = new ArrayList<>();
            for (Stratum stratum : List.of(Stratum.mod("kinds", Set.of("kinds"), mod, true, Set.of()), Stratum.pack(
                            Stratum.Band.STRATA_PACKS, "pack", pack, false, 0))) {
                for (Sample sample : Discovery.files(lang, stratum)) {
                    entries.add(StrataFixture.decode(lang, sample));
                }
            }
            assertThat(bake(lang, entries)).containsOnly(entry("a", "pack"), entry("b", "mod %s"), entry("c",
                            "pack_lang"),
                    entry("d", "lang_base"), entry("remove", "Delete"), entry("conditions", "Rules"));
        }
    }

    private static final class LateFunction extends LootFunction.Serializer<LootFunction> {

        private LateFunction(ResourceLocation id) {
            super(id, LootFunction.class);
        }

        @Override
        public void serialize(JsonObject json, LootFunction function, JsonSerializationContext context) { }

        @Override
        public LootFunction deserialize(JsonObject json, JsonDeserializationContext context,
                LootCondition[] conditions) {
            return new LootFunction(conditions) {

                @Override
                public ItemStack apply(ItemStack stack, Random random, LootContext context) {
                    return stack;
                }

            };
        }

    }

}
