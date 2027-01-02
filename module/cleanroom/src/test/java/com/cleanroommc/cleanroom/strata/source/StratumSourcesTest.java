/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.strata.Decoder;
import com.cleanroommc.cleanroom.strata.VanillaFunctions;
import com.cleanroommc.cleanroom.strata.VanillaLootTables;
import com.cleanroommc.cleanroom.strata.VanillaRecipes;
import com.cleanroommc.cleanroom.strata.Vein;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class StratumSourcesTest {

    private static final Map<String, String> FILES = Map.of("stratum.json", "{}", "data/forge/labels/item/iron.json",
            "{\"a\": 1}", "data/forge/labels/item/Gold.json", "{}", "data/forge/labels/notes.txt", "",
            "data/forge/other/x.json", "{}", "data/mymod/labels/steel.json", "{}", "data/Upper/labels/x.json", "{}",
            "assets/mymod/lang/en_us.lang", "");

    private static final Vein<?, ?> LABELS = Vein.server("labels", Decoder.json(json -> json)).build();

    @TempDir Path dir;

    private static Stratum mod(StratumIndex source, boolean aware) {
        return Stratum.mod("mymod", Set.of("mymod"), source, !aware, Set.of());
    }

    private static List<String> found(Stratum stratum, Vein<?, ?> vein) {
        return Discovery.files(vein, stratum).stream().map(sample -> sample.id() + " " + sample.name()).toList();
    }

    @Test
    void everyKindOfSourceListsAndReadsAlike() throws IOException {
        Map<String, Path> objects = new TreeMap<>(Comparator.reverseOrder());
        for (Map.Entry<String, String> file : FILES.entrySet()) {
            objects.put(file.getKey(), Files.writeString(dir.resolve("object" + objects.size()), file.getValue()));
        }
        for (StratumIndex source : List.of(StratumIndex.open(zip(dir.resolve("a.zip"), FILES)),
                StratumIndex.open(folder(dir.resolve("a"), FILES)), StratumIndex.indexed(dir, objects))) {
            try (source) {
                assertThat(source.directories("data")).containsExactly("Upper", "forge", "mymod");
                assertThat(source.directories("absent")).isEmpty();
                assertThat(source.files("data/forge/labels/")).containsExactly("data/forge/labels/item/Gold.json",
                        "data/forge/labels/item/iron.json", "data/forge/labels/notes.txt");
                assertThat(source.has("stratum.json")).isTrue();
                assertThat(source.has("data/forge")).isFalse();
                assertThat(source.read("data/forge/labels/item/iron.json")).asString(UTF_8).isEqualTo("{\"a\": 1}");
                assertThatExceptionOfType(NoSuchFileException.class).isThrownBy(() -> source.read("absent.json"));
            }
        }
    }

    @Test
    void filesStayOpenUntilTheLastViewCloses() throws IOException {
        Path path = zip(dir.resolve("a.zip"), FILES);
        StratumIndex first = StratumIndex.open(path);
        StratumIndex borrowed = first.borrow();
        first.close();
        first.close();
        assertThat(borrowed.read("stratum.json")).isNotNull();
        borrowed.close();
        assertThatIllegalStateException().isThrownBy(() -> borrowed.read("stratum.json"));
        assertThatIllegalStateException().isThrownBy(first::borrow);

        assertThat(borrowed.readEvenIfClosed("stratum.json")).asString(UTF_8).isEqualTo("{}");
        zip(path, Map.of("data/new/x/y.json", "{}"));
        try (StratumIndex reopened = StratumIndex.open(path)) {
            assertThat(reopened.directories("data")).containsExactly("new");
        }
    }

    @Test
    void discoversTheLowercaseFilesOfOneCategoryInAwareSourcesOnly() throws IOException {
        try (StratumIndex source = StratumIndex.open(zip(dir.resolve("a.zip"), FILES))) {
            assertThat(found(mod(source, true), LABELS)).containsExactly(
                    "forge:item/iron data/forge/labels/item/iron.json", "mymod:steel data/mymod/labels/steel.json");
            for (Stratum old : List.of(mod(source, false), Stratum.vanilla(source), Stratum.pack(
                            Stratum.Band.STRATA_PACKS, "old", source, true, 0))) {
                assertThat(found(old, LABELS)).isEmpty();
            }
        }
    }

    @Test
    void oldSourcesReadTheirOldLocationsWithoutForgesHelperFiles() throws IOException {
        try (StratumIndex source = StratumIndex.open(zip(dir.resolve("old.zip"), Map.of(
                        "assets/mymod/loot_tables/chests/Big.json", "{}", "assets/mymod/loot_tables/_constants.json",
                        "[]", "assets/mymod/functions/go.mcfunction", "", "data/mymod/loot_tables/ignored.json", "{}",
                        "assets/mymod/recipes/_factories.json", "{}", "assets/mymod/recipes/plate.json", "{}")))) {
            Stratum old = mod(source, false);
            assertThat(found(old, VanillaLootTables.LOOT_TABLES)).containsExactly(
                    "mymod:_constants assets/mymod/loot_tables/_constants.json",
                    "mymod:chests/big assets/mymod/loot_tables/chests/Big.json");
            assertThat(found(old,
                    VanillaRecipes.RECIPES)).containsExactly("mymod:plate assets/mymod/recipes/plate.json");
            assertThat(found(old, VanillaFunctions.FUNCTIONS)).isEmpty();
            assertThat(found(mod(source, true), VanillaLootTables.LOOT_TABLES)).containsExactly("mymod:ignored "
                            + "data/mymod/loot_tables/ignored.json");
        }
    }

    @Test
    void worldFilesMoveOnceAndNeverOverAnother() throws IOException {
        Path world = folder(dir.resolve("world"), Map.of("data/villages.dat", "", "data/functions/NS/Go.mcfunction",
                        "say hi", "data/loot_tables/stray.json", "{}", "data/loot_tables/ns/taken.json",
                        "{\"old\": true}", "strata/legacy/data/ns/loot_tables/taken.json", "{}",
                        "data/loot_tables/ns/same.json", "{}", "strata/legacy/data/ns/loot_tables/same.json", "{}"));
        Path data = world.resolve("data");
        Path target = world.resolve("strata/legacy/data");
        assertThat(WorldMigration.migrate(data, target, List.of("functions", "loot_tables"))).isEqualTo(1);
        assertThat(target.resolve("ns/functions/go.mcfunction")).hasContent("say hi");
        assertThat(target.resolve("ns/loot_tables/taken.json")).hasContent("{}");
        assertThat(data.resolve("loot_tables/ns/taken.json")).exists();
        assertThat(data.resolve("loot_tables/stray.json")).exists();
        assertThat(data.resolve("villages.dat")).exists();
        assertThat(data.resolve("loot_tables/ns/same.json")).doesNotExist();
        assertThat(data.resolve("functions")).doesNotExist();
        assertThat(WorldMigration.migrate(data, target, List.of("functions", "loot_tables"))).isZero();
    }

    @Test
    void linkedWorldFoldersStayWhereTheyAre() throws IOException {
        folder(dir, Map.of("shared/ns/chest.json", "{}", "world/data/loot_tables/own/chest.json", "{}"));
        Path data = dir.resolve("world/data");
        Path target = dir.resolve("world/strata/legacy/data");
        Files.createSymbolicLink(data.resolve("advancements"), dir.resolve("shared"));
        Files.createSymbolicLink(data.resolve("loot_tables/ns"), dir.resolve("shared/ns"));
        Files.createSymbolicLink(data.resolve("functions"), dir.resolve("nowhere"));

        assertThat(WorldMigration.migrate(data, target, List.of("loot_tables", "advancements",
                        "functions"))).isEqualTo(1);
        assertThat(target.resolve("own/loot_tables/chest.json")).exists();
        assertThat(dir.resolve("shared/ns/chest.json")).exists();
        for (String link : List.of("advancements", "loot_tables/ns", "functions")) {
            assertThat(data.resolve(link)).isSymbolicLink();
        }
    }

}
