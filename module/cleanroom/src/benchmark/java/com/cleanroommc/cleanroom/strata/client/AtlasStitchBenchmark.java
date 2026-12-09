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
import org.openjdk.jmh.annotations.Warmup;

import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.util.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Packs a modpack-shaped sprite set through {@link Stitcher}. Most sprites are 16x16, with fewer at each larger power
 * of two and some 24x24. Setup prints the atlas size and fill.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class AtlasStitchBenchmark {

    static final int LEVELS = 4;

    @Param({ "3300", "20000", "60000" }) public int sprites;

    private List<TextureAtlasSprite> set;

    static List<TextureAtlasSprite> sprites(int count) {
        Random random = new Random(1);
        TextureMap map = new TextureMap("textures");
        List<TextureAtlasSprite> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int roll = random.nextInt(1000);
            int side = roll < 800 ? 16 : roll < 920 ? 32 : roll < 970 ? 64 : roll < 990 ? 128 : roll < 996 ? 256 : 24;
            TextureAtlasSprite sprite = map.registerSprite(new ResourceLocation("bench", "s" + i));
            sprite.setIconWidth(side);
            sprite.setIconHeight(side);
            list.add(sprite);
        }
        return list;
    }

    static Stitcher stitch(List<TextureAtlasSprite> set) {
        Stitcher stitcher = new Stitcher(16384, 16384, 0, LEVELS);
        for (TextureAtlasSprite sprite : set) {
            stitcher.addSprite(sprite);
        }
        stitcher.doStitch();
        return stitcher;
    }

    @Setup
    public void setUp() {
        set = sprites(sprites);
        long area = 0;
        for (TextureAtlasSprite sprite : set) {
            int side = (sprite.getIconWidth() + 15) & -16;
            area += (long) side * side;
        }
        Stitcher stitcher = stitch(set);
        System.out.printf("%n%d sprites: %dx%d, %.1f%% filled%n", sprites, stitcher.getCurrentWidth(),
                stitcher.getCurrentHeight(), 100.0 * area / stitcher.getCurrentWidth() / stitcher.getCurrentHeight());
    }

    @Benchmark
    public List<TextureAtlasSprite> pack() {
        return stitch(set).getStichSlots();
    }

}
