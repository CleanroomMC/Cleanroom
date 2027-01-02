/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.strata.StrataFixture;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.AssetPacks;
import com.cleanroommc.cleanroom.strata.source.Discovery;
import com.cleanroommc.cleanroom.strata.source.Sample;
import com.cleanroommc.cleanroom.strata.source.Strata;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.client.audio.SoundList;
import net.minecraft.client.resources.FallbackResourceManager;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Tuple;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.cleanroommc.cleanroom.strata.StrataFixture.bake;
import static com.cleanroommc.cleanroom.strata.StrataFixture.folder;
import static com.cleanroommc.cleanroom.strata.StrataFixture.zip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VanillaSoundsTest {

    private static final ResourceLocation MINECRAFT = new ResourceLocation("minecraft", "sounds");
    private static final ResourceLocation OTHER = new ResourceLocation("other", "sounds");

    private final StrataResourceManager manager = new StrataResourceManager(Map.of(), new MetadataSerializer());

    @TempDir Path dir;

    private static List<String> describe(List<Tuple<ResourceLocation, SoundList>> events) {
        return events.stream()
                .map(event -> event.getFirst() + (event.getSecond().canReplaceExisting() ? " replaces" : "")
                        + event.getSecond()
                                .getSounds()
                                .stream()
                                .map(sound -> " " + sound.getSoundLocation() + "@" + sound.getVolume()
                                        + (sound.isStreaming() ? " streams" : ""))
                                .collect(Collectors.joining()))
                .toList();
    }

    @AfterEach
    void close() {
        manager.begin();
        manager.publish(false);
        AssetPacks.update(List.of(), null);
    }

    @Test
    void eventsMergeAsTheResourceManagerReadsThem() throws Exception {
        List<IResourcePack> packs = List.of(new FileResourcePack(zip(dir.resolve("low.zip"), Map.of("pack.mcmeta", "{}",
                                        "assets/minecraft/sounds.json",
                                        "{\"dig\":{\"sounds\":[\"low\"]},\"cave\":{\"sounds\":[{\"name\":\"cave1\",\"stream\":true,\"volume\":0.5}]}}",
                                        "assets/other/sounds.json",
                                        "{\"one\":{\"sounds\":[{\"name\":\"minecraft:dig\",\"type\":\"event\"}]}}",
                                        "assets/broken/sounds.json", "{\"b\":", "assets/broken/sounds/sounds.json",
                                        "{}")).toFile()),
                new FolderResourcePack(folder(dir.resolve("high"), Map.of("pack.mcmeta", "{}",
                                        "assets/minecraft/sounds.json",
                                        "{\"dig\":{\"replace\":true,\"sounds\":[\"high\"]}}",
                                        "assets/other/sounds.json", "{\"two\":{\"sounds\":[\"two\"]}}")).toFile()));
        manager.begin();
        packs.forEach(pack -> manager.add(pack, pack.getResourceDomains()));
        manager.publish(true);
        AssetPacks.update(manager.assetPacks(), null);
        IResourceManager reference = mock(IResourceManager.class);
        when(reference.getResourceDomains()).thenReturn(manager.getResourceDomains());
        for (String namespace : manager.getResourceDomains()) {
            FallbackResourceManager vanilla = new FallbackResourceManager(new MetadataSerializer());
            packs.forEach(vanilla::addResourcePack);
            when(reference.getAllResources(new ResourceLocation(namespace,
                    "sounds.json"))).thenAnswer(call -> vanilla.getAllResources(call.getArgument(0)));
        }

        Map<Namespaced, List<Deposit<VanillaSounds.SoundsFile>>> prepared = prepare();
        assertThat(prepared).containsOnlyKeys(MINECRAFT, OTHER);
        List<String> loaded = describe(VanillaSounds.load(reference, prepared, _ -> false));
        assertThat(loaded)
                .containsExactlyInAnyOrder("minecraft:dig minecraft:low@1.0",
                        "minecraft:cave minecraft:cave1@0.5 streams", "minecraft:dig replaces minecraft:high@1.0",
                        "other:one minecraft:dig@1.0", "other:two minecraft:two@1.0")
                .containsSubsequence("minecraft:dig minecraft:low@1.0", "minecraft:dig replaces minecraft:high@1.0");
        assertThat(describe(VanillaSounds.load(reference, null, _ -> false))).isEqualTo(loaded);
        assertThat(describe(VanillaSounds.load(reference, Map.of(MINECRAFT, prepared.get(MINECRAFT)),
                file -> file.getNamespace().equals("other")))).isEqualTo(loaded);

        // Programmatic sounds for a namespace absent from manager.getResourceDomains() are still loaded
        ResourceLocation codeOnly = new ResourceLocation("codeonly", "sounds");
        Deposit<VanillaSounds.SoundsFile> contributed = new Deposit<>(codeOnly, Stratum.code("codeonly", false),
                VanillaSounds.SoundsFile.parse(
                        new java.io.StringReader("{\"ping\":{\"sounds\":[\"codeonly:ping1\"]}}")));
        assertThat(describe(VanillaSounds.load(reference, Map.of(codeOnly, List.of(contributed)),
                _ -> false))).containsExactly("codeonly:ping codeonly:ping1@1.0");
    }

    private Map<Namespaced, List<Deposit<VanillaSounds.SoundsFile>>> prepare() throws IOException {
        List<Deposit<VanillaSounds.SoundsFile>> entries = new ArrayList<>();
        try (Strata stack = new Strata(AssetPacks.ASSETS.capture().get())) {
            for (Stratum stratum : stack.layers()) {
                for (Sample file : Discovery.files(VanillaSounds.SOUNDS, stratum)) {
                    try {
                        entries.add(StrataFixture.decode(VanillaSounds.SOUNDS, file));
                    } catch (Exception malformed) {
                        // The pipeline drops a file that fails to parse, as vanilla skips it
                    }
                }
            }
        }
        return bake(VanillaSounds.SOUNDS, entries);
    }

}
