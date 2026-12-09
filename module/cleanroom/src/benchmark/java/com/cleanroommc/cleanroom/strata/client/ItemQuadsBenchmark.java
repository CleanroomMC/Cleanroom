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

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraftforge.client.model.ItemLayerModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Builds the quads of an item sprite: a blob with a ragged rim, like a tool or an ingot.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class ItemQuadsBenchmark {

    @Param({ "16x1", "16x32", "128x1" }) public String shape;

    private TextureAtlasSprite sprite;

    @Setup
    public void setUp() {
        String[] parts = shape.split("x");
        int size = Integer.parseInt(parts[0]);
        Random random = new Random(1);
        List<int[][]> frames = new ArrayList<>();
        for (int frame = 0; frame < Integer.parseInt(parts[1]); frame++) {
            int[] pixels = new int[size * size];
            for (int v = 0; v < size; v++) {
                for (int u = 0; u < size; u++) {
                    double x = (u + 0.5) / size - 0.5;
                    double y = (v + 0.5) / size - 0.5;
                    if (x * x + y * y < 0.12 + random.nextDouble() * 0.06) {
                        pixels[v * size + u] = 0xFFFFFFFF;
                    }
                }
            }
            frames.add(new int[][] { pixels });
        }
        sprite = new TextureAtlasSprite("bench") { };
        sprite.setIconWidth(size);
        sprite.setIconHeight(size);
        sprite.setFramesTextureData(frames);
    }

    @Benchmark
    public List<BakedQuad> quads() {
        return ItemLayerModel.getQuadsForSprite(0, sprite, DefaultVertexFormats.ITEM, Optional.empty());
    }

}
