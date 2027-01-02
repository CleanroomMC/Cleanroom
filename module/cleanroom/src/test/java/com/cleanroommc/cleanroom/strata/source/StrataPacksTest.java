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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.util.FileSchema;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.launchwrapper.Launch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

class StrataPacksTest {

    private static final String LONG_LISTING = "pack/assets/ns%d/lang/f%d.lang";

    private final File home = Launch.minecraftHome;

    @TempDir Path dir;

    private static Stratum mod(String id, String... after) {
        return Stratum.mod(id, Set.of(id), null, false, Set.of(after));
    }

    private static Stratum pack(Stratum.Band band, String name, int index) {
        return Stratum.pack(band, name, null, false, index);
    }

    private static List<String> names(List<Path> packs) {
        return packs.stream().map(pack -> pack.getFileName().toString()).toList();
    }

    private static void close(List<Stratum> strata) throws IOException {
        for (Stratum stratum : strata) {
            stratum.source().close();
        }
    }

    private static void touch(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::exists).toList()) {
                Files.setLastModifiedTime(file, FileTime.fromMillis(1_000_000));
            }
        }
    }

    private static List<Stratum> assets() {
        return AssetPacks.ASSETS.capture().get();
    }

    @AfterEach
    void reset() {
        AssetPacks.update(List.of(), null);
        Launch.minecraftHome = home;
    }

    @Test
    void bandsOutrankPositionsAndTiesKeepTheirOrder() {
        assertThat(PackOrder.NONE.apply(List.of(pack(Stratum.Band.WORLD_OVERRIDES, "a", 0), pack(
                        Stratum.Band.STRATA_PACKS, "a", 1),
                mod("first"), mod("second"), Stratum.vanilla(null), Stratum.code("mymod", false))))
                .extracting(Stratum::name)
                .containsExactly("mymod (code)", "minecraft", "first", "second", "strata/a", "world/a");
    }

    @Test
    void anOrderRaisesWhatItListsInsideItsBandAndDropsDisabledPacks() {
        Stratum many = Stratum.mod("first", Set.of("first", "alias"), null, false, Set.of());
        List<Stratum> strata = List.of(many, mod("other"), pack(Stratum.Band.STRATA_PACKS, "a", 2), pack(
                        Stratum.Band.STRATA_PACKS, "b", 3),
                pack(Stratum.Band.STRATA_PACKS, "off", 4));
        PackOrder order = new PackOrder(List.of("strata/b", "strata/a", "alias"), Set.of("strata/off", "other"));
        assertThat(order.apply(strata))
                .extracting(Stratum::name)
                .containsExactly("other", "first", "strata/b", "strata/a");
    }

    @Test
    void theWorldsOrderLiesOverTheInstances() {
        PackOrder instance = new PackOrder(List.of("a", "b"), Set.of("c", "d"));
        PackOrder merged = instance.then(new PackOrder(List.of("a", "c"), Set.of("e")));
        assertThat(merged).isEqualTo(new PackOrder(List.of("b", "a", "c"), Set.of("d", "e")));
        assertThat(instance.then(PackOrder.NONE)).isEqualTo(instance);
    }

    @Test
    void orderFilesRoundTripAndMalformedOnesCountAsNone() throws IOException {
        PackOrder order = new PackOrder(List.of("strata/a"), Set.of("strata/b"));
        PackOrder.write(dir, order.order(), order.disabled());
        assertThat(PackOrder.read(dir)).isEqualTo(order);
        PackOrder.write(dir, List.of(), Set.of());
        assertThat(dir.resolve(PackOrder.FILE)).doesNotExist();

        assertThat(PackOrder.read(null)).isEqualTo(PackOrder.NONE);
        assertThat(PackOrder.read(dir)).isEqualTo(PackOrder.NONE);
        Files.writeString(dir.resolve(PackOrder.FILE), "{\"order\": [1]}");
        assertThat(PackOrder.read(dir)).isEqualTo(PackOrder.NONE);
    }

    @Test
    void aNewerOrderFileStopsTheLoadAndIsNeverOverwritten() throws IOException {
        Path file = Files.writeString(dir.resolve(PackOrder.FILE), "{\"schema\": 2, \"order\": [\"a\"]}");
        assertThatExceptionOfType(FileSchema.UnsupportedSchemaException.class).isThrownBy(() -> PackOrder.read(dir));
        assertThatExceptionOfType(FileSchema.UnsupportedSchemaException.class).isThrownBy(() -> PackOrder.write(dir,
                List.of("b"), Set.of()));
        assertThat(file).content().contains("\"schema\": 2");
    }

    @Test
    void aFolderOfPacksSortsTheSameEverywhereAndSkipsJunk() throws IOException {
        folder(dir, Map.of("armor/stratum.json", "{}", "Tweaks/data/x/y/z.json", "{}", "old/pack.mcmeta", "{}",
                        "legacy/stratum.json", "{}", ".git/HEAD", "", "__MACOSX/x", "", "readme.txt", ""));
        zip(dir.resolve("zipped.zip"), Map.of("stratum.json", "{}"));
        List<Stratum> strata = StratumProviders.packs(Stratum.Band.WORLD_OVERRIDES, dir);
        // What a world's own files moved to sits under the player's packs
        assertThat(PackOrder.NONE.apply(strata))
                .extracting(Stratum::name)
                .containsExactly("world/legacy", "world/Tweaks", "world/armor", "world/old", "world/zipped.zip");
        assertThat(strata).filteredOn(Stratum::legacy).extracting(Stratum::name).containsExactly("world/old");
        close(strata);
    }

    @Test
    void linksToOnePackCountOnceUnderTheirHighestName() throws IOException {
        for (String pack : List.of("b", "d", "off")) {
            Files.createDirectories(dir.resolve(pack));
        }
        for (Map.Entry<String, String> link : Map.of("a", "d", "z", "b", "hidden", "off", "gone", "nowhere")
                .entrySet()) {
            Files.createSymbolicLink(dir.resolve(link.getKey()), dir.resolve(link.getValue()));
        }
        Files.writeString(dir.resolve("UPPER.ZIP"), "");
        Files.writeString(dir.resolve("mod.jar"), "");
        Files.writeString(dir.resolve(PackOrder.FILE),
                "{\"order\": [\"strata/a\"], \"disabled\": [\"strata/hidden\"]}");
        assertThat(names(StratumProviders.strataPacks(dir))).containsExactly("UPPER.ZIP", "z", "d");
    }

    @Test
    void aNewerPackStopsTheLoadUnlessItIsDisabled() throws IOException {
        folder(dir, Map.of("current/stratum.json", "{\"schema\": 1}"));
        zip(dir.resolve("new.zip"), Map.of("stratum.json", "{\"schema\": 2}"));
        assertThatExceptionOfType(FileSchema.UnsupportedSchemaException.class)
                .isThrownBy(() -> StratumProviders.strataPacks(dir))
                .withMessageContaining("new.zip");
        Files.writeString(dir.resolve(PackOrder.FILE), "{\"disabled\": [\"strata/new.zip\"]}");
        assertThat(names(StratumProviders.strataPacks(dir))).containsExactly("current");
    }

    @Test
    void theStampChangesWithTheFilesAlone() throws IOException {
        Path[] copies = new Path[2];
        for (int copy = 0; copy < 2; copy++) {
            copies[copy] = Files.createDirectories(dir.resolve("strata" + copy));
            for (int i = 0; i < 100; i++) {
                // File systems tend to list by creation order
                int n = copy == 0 ? i : 99 - i;
                folder(copies[copy], Map.of(LONG_LISTING.formatted(n % 7, n), "a=" + n));
            }
            touch(copies[copy]);
        }
        long before = StratumProviders.stamp(copies[0]);
        assertThat(StratumProviders.stamp(copies[1])).isEqualTo(before);
        Files.createSymbolicLink(copies[0].resolve("gone.zip"), dir.resolve("nowhere.zip"));
        assertThat(StratumProviders.stamp(copies[0])).isEqualTo(before);

        Files.move(copies[0].resolve(LONG_LISTING.formatted(0, 0)), copies[0].resolve(LONG_LISTING.formatted(0, 700)));
        touch(copies[0]);
        assertThat(StratumProviders.stamp(copies[0])).isNotEqualTo(before);
        folder(copies[1], Map.of(LONG_LISTING.formatted(0, 0), "a=longer"));
        touch(copies[1]);
        assertThat(StratumProviders.stamp(copies[1])).isNotEqualTo(before);
    }

    @Test
    void metadataFallsBackToTheOldFilesPieceByPiece() throws IOException {
        String old = "{\"pack\": {\"pack_format\": 3, \"description\": \"Old text\"}}";
        StratumMetadata legacy = metadata(Map.of("pack.mcmeta", old, "pack.png", "old icon"));
        assertThat(legacy.name()).isNull();
        assertThat(legacy.summary()).contains("Old text");
        assertThat(legacy.icon()).asString(UTF_8).isEqualTo("old icon");
        assertThat(metadata(Map.of("pack.mcmeta", old, "stratum.json", "{ \"id\": ")).summary()).contains("Old text");

        StratumMetadata partial = metadata(Map.of("pack.mcmeta", old, "pack.png", "old icon", "stratum.json",
                "{\"id\": \"tweaks\", \"version\": \"1\", \"art\": {\"icon\": \"nowhere.png\"}}"));
        assertThat(partial.name()).isEqualTo("tweaks");
        assertThat(partial.description()).contains("Old text");
        assertThat(partial.icon()).asString(UTF_8).isEqualTo("old icon");

        StratumMetadata full = metadata(Map.of("pack.mcmeta", old, "pack.png", "old icon", "art/icon.png", "icon",
                "stratum.json",
                """
                {"id": "tweaks", "version": "1.2.0", "name": "Tweaks", "summary": "Short.",
                 "description": "Long text.", "art": {"icon": "/art/icon.png"},
                 "requires": {"jei": "[4,)"}, "optional": {"ic2": "*"}, "conflicts": {"oldtweaks": "*"}}"""));
        assertThat(List.of(full.name(), full.version(), full.summary(), full.description())).containsExactly("Tweaks",
                "1.2.0", "Short.", "Long text.");
        assertThat(full.icon()).asString(UTF_8).isEqualTo("icon");
        assertThat(full.dependencies()).extracting(Dependency::id).containsExactlyInAnyOrder("jei", "ic2");
        assertThat(full.conflicts()).extracting(Dependency::id).containsExactly("oldtweaks");
    }

    private StratumMetadata metadata(Map<String, String> files) throws IOException {
        Path pack = Files.createTempDirectory(dir, "pack");
        try (StratumIndex source = StratumIndex.open(folder(pack, files))) {
            return StratumMetadata.read(source);
        }
    }

}
