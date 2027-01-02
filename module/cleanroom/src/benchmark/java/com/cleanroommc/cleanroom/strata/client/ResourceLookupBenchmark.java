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
import org.openjdk.jmh.infra.Blackhole;

import net.minecraft.client.resources.FallbackResourceManager;
import net.minecraft.client.resources.FileResourcePack;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * One pass of {@code getResource} over every asset a generated pack holds, as a texture or model load asks for them,
 * each with its {@code .mcmeta} probe. The pack is 88 mod jars of 260 assets each, a fifth of them also holding
 * {@code minecraft} assets, under a resource pack of 3,000 {@code minecraft} files, as a zip or a folder. {@code read}
 * also reads each file.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ResourceLookupBenchmark {

    private static final int MODS = 88;
    private static final int TEXTURES = 200;
    private static final int MODELS = 60;
    private static final int OVERRIDES = 3_000;

    @Param({ "vanilla", "strata" }) public String manager;
    @Param({ "zip", "folder" }) public String resourcePack;
    @Param({ "false", "true" }) public boolean read;

    private Path dir;
    private IResourceManager resources;
    private List<ResourceLocation> locations;

    private static void zip(Path path, List<String> names) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String name : names) {
                out.putNextEntry(new ZipEntry(name));
                out.write(name.getBytes());
                out.closeEntry();
            }
        }
    }

    private static void folder(Path path, List<String> names) throws IOException {
        for (String name : names) {
            Path file = path.resolve(name);
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                out.write(name.getBytes());
            }
        }
    }

    @Setup
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("resource-lookup");
        List<IResourcePack> packs = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        for (int mod = 0; mod < MODS; mod++) {
            List<String> files = new ArrayList<>();
            for (int i = 0; i < TEXTURES; i++) {
                files.add("assets/mod" + mod + "/textures/blocks/t" + i + ".png");
                if (i % 10 == 0) {
                    files.add("assets/mod" + mod + "/textures/blocks/t" + i + ".png.mcmeta");
                }
            }
            for (int i = 0; i < MODELS; i++) {
                files.add("assets/mod" + mod + "/models/block/m" + i + ".json");
            }
            if (mod % 5 == 0) {
                for (int i = 0; i < 20; i++) {
                    files.add("assets/minecraft/textures/blocks/v" + (mod * 20 + i) + ".png");
                }
            }
            Path jar = dir.resolve("mod" + mod + ".jar");
            zip(jar, files);
            packs.add(new FileResourcePack(jar.toFile()));
            names.addAll(files);
        }
        List<String> overrides = new ArrayList<>();
        for (int i = 0; i < OVERRIDES; i++) {
            overrides.add("assets/minecraft/textures/blocks/v" + i + ".png");
        }
        Path pack = dir.resolve(resourcePack.equals("zip") ? "pack.zip" : "pack");
        if (resourcePack.equals("zip")) {
            zip(pack, overrides);
            packs.add(new FileResourcePack(pack.toFile()));
        } else {
            folder(pack, overrides);
            packs.add(new FolderResourcePack(pack.toFile()));
        }
        names.addAll(overrides);

        MetadataSerializer serializer = new MetadataSerializer();
        Map<String, FallbackResourceManager> domains = new ConcurrentHashMap<>();
        for (IResourcePack resourcePack : packs) {
            for (String domain : resourcePack.getResourceDomains()) {
                domains.computeIfAbsent(domain, _ -> new FallbackResourceManager(serializer))
                        .addResourcePack(resourcePack);
            }
        }
        if (manager.equals("vanilla")) {
            resources = new IResourceManager() {

                @Override
                public Set<String> getResourceDomains() {
                    return domains.keySet();
                }

                @Override
                public IResource getResource(ResourceLocation location) throws IOException {
                    FallbackResourceManager domain = domains.get(location.getNamespace());
                    if (domain == null) {
                        throw new FileNotFoundException(location.toString());
                    }
                    return domain.getResource(location);
                }

                @Override
                public List<IResource> getAllResources(ResourceLocation location) {
                    throw new UnsupportedOperationException();
                }

            };
        } else {
            StrataResourceManager strata = new StrataResourceManager(domains, serializer);
            strata.begin();
            for (IResourcePack resourcePack : packs) {
                strata.add(resourcePack, resourcePack.getResourceDomains());
            }
            strata.publish(false);
            resources = strata;
        }
        locations = names.stream().filter(name -> !name.endsWith(".mcmeta")).map(name -> {
            String[] parts = name.split("/", 3);
            return new ResourceLocation(parts[1], parts[2]);
        }).toList();
    }

    @TearDown
    public void tearDown() throws IOException {
        if (resources instanceof StrataResourceManager strata) {
            strata.begin();
            strata.publish(false);
        }
        MoreFiles.deleteRecursively(dir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public void lookup(Blackhole blackhole) throws IOException {
        for (ResourceLocation location : locations) {
            try (IResource resource = resources.getResource(location)) {
                blackhole.consume(read ? resource.getInputStream().readAllBytes() : resource.hasMetadata());
            }
        }
    }

}
