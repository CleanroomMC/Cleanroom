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

import net.minecraft.client.renderer.texture.PngSizeInfo;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import net.minecraft.client.resources.data.AnimationMetadataSectionSerializer;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

/**
 * Loads an atlas's sprites as {@code TextureMap} does before stitching: 3,000 16x16 and 300 32x32 PNGs with 4 mipmap
 * levels, from a folder pack. {@code vanilla} runs vanilla's steps one sprite after another, reading each PNG three
 * times. {@code threads} is {@code cleanroom.threads} for Strata. Needs a display, for {@code TextureUtil}'s static init.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 2, time = 5)
@Measurement(iterations = 5, time = 5)
@Fork(1)
public class AtlasLoadBenchmark {

    private static final int LEVELS = 4;

    @Param({ "vanilla", "1", "2", "4", "8" }) public String threads;

    private Path dir;
    private StrataResourceManager manager;
    private List<String> names;

    private static void png(Path file, int side, Random random) throws IOException {
        BufferedImage image = new BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                image.setRGB(x, y, random.nextInt(4) == 0 ? 0 : random.nextInt());
            }
        }
        Files.createDirectories(file.getParent());
        ImageIO.write(image, "png", file.toFile());
    }

    @Setup
    public void setUp() throws IOException {
        AtlasUploadBenchmark.createContext();
        if (TextureUtil.MISSING_TEXTURE_DATA.length == 0) {
            throw new IllegalStateException();
        }
        if (!threads.equals("vanilla")) {
            System.setProperty("cleanroom.threads", threads);
        }

        dir = Files.createTempDirectory("atlas-load");
        Random random = new Random(1);
        names = new ArrayList<>();
        for (int i = 0; i < 3_300; i++) {
            png(dir.resolve("assets/bench/textures/blocks/s" + i + ".png"), i < 3_000 ? 16 : 32, random);
            names.add("bench:blocks/s" + i);
        }
        MetadataSerializer serializer = new MetadataSerializer();
        serializer.registerMetadataSectionType(new AnimationMetadataSectionSerializer(),
                AnimationMetadataSection.class);
        manager = new StrataResourceManager(Map.of(), serializer);
        IResourcePack pack = new FolderResourcePack(dir.toFile());
        manager.begin();
        manager.add(pack, pack.getResourceDomains());
        manager.publish(false);
    }

    @TearDown
    public void tearDown() throws IOException {
        manager.begin();
        manager.publish(false);
        MoreFiles.deleteRecursively(dir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public Object load() throws IOException {
        TextureMap map = new TextureMap("textures");
        map.setMipmapLevels(LEVELS);
        for (String name : names) {
            map.registerSprite(new ResourceLocation(name));
        }
        Stitcher stitcher = new Stitcher(16384, 16384, 0, LEVELS);
        if (threads.equals("vanilla")) {
            for (String name : names) {
                TextureAtlasSprite sprite = map.getTextureExtry(name);
                ResourceLocation file = new ResourceLocation("bench", "textures/" + name.substring(6) + ".png");
                PngSizeInfo size = PngSizeInfo.makeFromResource(manager.getResource(file));
                try (IResource resource = manager.getResource(file)) {
                    sprite.loadSprite(size, resource.getMetadata("animation") != null);
                }
                try (IResource resource = manager.getResource(file)) {
                    sprite.loadSpriteFrames(resource, LEVELS + 1);
                }
                sprite.generateMipmaps(LEVELS);
                stitcher.addSprite(sprite);
            }
            return stitcher;
        }
        Map<String, TextureAtlasSprite> registered = new HashMap<>();
        for (String name : names) {
            registered.put(name, map.getTextureExtry(name));
        }
        return StrataAtlas.preload(map, manager, stitcher, registered, new HashSet<>(), Integer.MAX_VALUE, 1 << LEVELS);
    }

}
