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

import com.cleanroommc.cleanroom.strata.StrataPipeline;
import com.cleanroommc.cleanroom.strata.StrataRegistry;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.source.AssetPacks;
import com.cleanroommc.cleanroom.util.Namespaced;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.client.audio.SoundList;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Tuple;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Collects every sound event as {@code SoundHandler.onResourceManagerReload} does, from a {@code sounds.json} of
 * vanilla's size, 1,100 events, and 150 mod jars of 40 events each. {@code manager} reads and parses each file through
 * the resource manager on one thread. {@code strata} bakes the sounds as the client does when it needs them before its
 * first ASSETS reload, then collects them. {@code collect} only collects already parsed files, which is all the client
 * thread does once the reload has parsed them.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 5)
@Measurement(iterations = 5, time = 5)
@Fork(1)
public class SoundLoadBenchmark {

    private static final int MODS = 150;

    @Param({ "manager", "strata", "collect" }) public String mode;

    private Path dir;
    private StrataResourceManager manager;
    private StrataPipeline pipeline;
    private Map<Namespaced, List<Deposit<VanillaSounds.SoundsFile>>> parsed;

    private static String sounds(String namespace, int events, Random random) {
        StringBuilder json = new StringBuilder("{");
        for (int i = 0; i < events; i++) {
            json.append(i > 0 ? "," : "").append("\"").append(namespace).append(".event").append(i).append("\":{");
            json.append("\"subtitle\":\"subtitles.").append(namespace).append('.').append(i).append("\",\"sounds\":[");
            int count = 1 + random.nextInt(5);
            for (int j = 0; j < count; j++) {
                json.append(j > 0 ? "," : "");
                if (random.nextInt(4) == 0) {
                    json.append("{\"name\":\"")
                            .append(namespace)
                            .append(":sound/")
                            .append(i)
                            .append('_')
                            .append(j)
                            .append("\",\"volume\":0.8,\"pitch\":1.2,\"weight\":2}");
                } else {
                    json.append('"').append(namespace).append(":sound/").append(i).append('_').append(j).append('"');
                }
            }
            json.append("]}");
        }
        return json.append('}').toString();
    }

    private static Path jar(Path file, String namespace, String sounds) throws IOException {
        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("pack.mcmeta"));
            zip.write("{\"pack\":{\"pack_format\":3,\"description\":\"\"}}".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("assets/" + namespace + "/sounds.json"));
            zip.write(sounds.getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 20; i++) {
                zip.putNextEntry(new ZipEntry("assets/" + namespace + "/textures/blocks/t" + i + ".png"));
            }
        }
        return file;
    }

    private static List<String> describe(List<Tuple<ResourceLocation, SoundList>> events) {
        return events.stream().map(event -> event.getFirst() + " " + event.getSecond().getSounds().size()).toList();
    }

    @Setup
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("sound-load");
        Random random = new Random(1);
        List<IResourcePack> packs = new ArrayList<>();
        packs.add(new FileResourcePack(jar(dir.resolve("vanilla.zip"), "minecraft", sounds("minecraft", 1_100,
                                random)).toFile()));
        for (int i = 0; i < MODS; i++) {
            packs.add(new FileResourcePack(jar(dir.resolve("mod" + i + ".jar"), "mod" + i, sounds("mod" + i, 40,
                                    random)).toFile()));
        }
        manager = new StrataResourceManager(Map.of(), new MetadataSerializer());
        manager.begin();
        for (IResourcePack pack : packs) {
            manager.add(pack, pack.getResourceDomains());
        }
        manager.publish(true);
        StrataRegistry registry = new StrataRegistry().open();
        registry.register("minecraft", VanillaSounds.SOUNDS);
        registry.freeze();
        pipeline = new StrataPipeline(registry, _ -> { });
        List<String> a = describe(VanillaSounds.load(manager, null, _ -> false));
        List<String> b = describe(strata());
        if (!a.equals(b) || a.size() != 1_100 + MODS * 40) {
            throw new IllegalStateException("Strata collected " + b.size() + " events, the manager " + a.size());
        }
    }

    @TearDown
    public void tearDown() throws IOException {
        AssetPacks.update(List.of(), null);
        manager.begin();
        manager.publish(false);
        MoreFiles.deleteRecursively(dir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public Object load() {
        return switch (mode) {
            case "manager" -> VanillaSounds.load(manager, null, _ -> false);
            case "collect" -> VanillaSounds.load(manager, parsed, _ -> false);
            default -> strata();
        };
    }

    private List<Tuple<ResourceLocation, SoundList>> strata() {
        parsed = pipeline.prepareNow(VanillaSounds.SOUNDS);
        return VanillaSounds.load(manager, parsed, _ -> false);
    }

}
