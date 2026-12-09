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
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.client.model.pipeline.IVertexConsumer;
import net.minecraftforge.client.model.pipeline.LightUtil;
import net.minecraftforge.client.model.pipeline.UnpackedBakedQuad;

import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * Pipes item-format quads into a lighter-shaped consumer. {@code packed} is {@link BakedQuad#pipe}, which unpacks each
 * element through a per-format {@code VertexUnpacker}. {@code packedGeneric} is Forge's original
 * {@code LightUtil.putBakedQuad}, which works each element out again. {@code unpacked} is stock Forge's {@code UnpackedBakedQuad.pipe}, which hands over the float arrays it keeps.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class QuadPipeBenchmark {

    private static final VertexFormat FROM = DefaultVertexFormats.ITEM;
    // VertexLighterFlat's format, equal to the one LightUtil maps without a lookup
    private static final VertexFormat TO = new VertexFormat(DefaultVertexFormats.BLOCK).addElement(
            new VertexFormatElement(0, VertexFormatElement.EnumType.FLOAT, VertexFormatElement.EnumUsage.NORMAL, 4));

    @Param({ "4096" }) public int quads;

    private BakedQuad[] packed;
    private float[][][][] unpacked;
    private Sink sink;

    @Setup
    public void setUp() {
        Random random = new Random(1);
        TextureAtlasSprite sprite = new TextureMap("textures").registerSprite(new ResourceLocation("bench", "quad"));
        packed = new BakedQuad[quads];
        unpacked = new float[quads][][][];
        for (int i = 0; i < quads; i++) {
            float[][][] data = new float[4][FROM.getElementCount()][4];
            for (float[][] vertex : data) {
                for (float[] element : vertex) {
                    for (int j = 0; j < 4; j++) {
                        element[j] = random.nextFloat();
                    }
                }
            }
            unpacked[i] = data;
            EnumFacing face = EnumFacing.byIndex(i % 6);
            packed[i] = new UnpackedBakedQuad(data, -1, face, sprite, true, FROM);
        }
        sink = new Sink();
    }

    @Benchmark
    public float packed() {
        for (BakedQuad quad : packed) {
            quad.pipe(sink);
        }
        return sink.sum;
    }

    @Benchmark
    public float packedGeneric() {
        float[] data = new float[4];
        for (BakedQuad quad : packed) {
            int[] elementMap = LightUtil.mapFormats(sink.getVertexFormat(), FROM);
            sink.setTexture(quad.getSprite());
            sink.setQuadOrientation(quad.getFace());
            sink.setApplyDiffuseLighting(quad.shouldApplyDiffuseLighting());
            for (int v = 0; v < 4; v++) {
                for (int e = 0; e < TO.getElementCount(); e++) {
                    if (elementMap[e] != FROM.getElementCount()) {
                        LightUtil.unpack(quad.getVertexData(), data, FROM, v, elementMap[e]);
                        sink.put(e, data);
                    } else {
                        sink.put(e);
                    }
                }
            }
        }
        return sink.sum;
    }

    @Benchmark
    public float unpacked() {
        for (int i = 0; i < quads; i++) {
            BakedQuad quad = packed[i];
            float[][][] data = unpacked[i];
            int[] elementMap = LightUtil.mapFormats(sink.getVertexFormat(), FROM);
            sink.setQuadTint(quad.getTintIndex());
            sink.setTexture(quad.getSprite());
            sink.setApplyDiffuseLighting(quad.shouldApplyDiffuseLighting());
            sink.setQuadOrientation(quad.getFace());
            for (int v = 0; v < 4; v++) {
                for (int e = 0; e < TO.getElementCount(); e++) {
                    if (elementMap[e] != FROM.getElementCount()) {
                        sink.put(e, data[v][elementMap[e]]);
                    } else {
                        sink.put(e);
                    }
                }
            }
        }
        return sink.sum;
    }

    private static final class Sink implements IVertexConsumer {

        private final float[][] copy = new float[TO.getElementCount()][4];

        private float sum;

        @Override
        public VertexFormat getVertexFormat() {
            return TO;
        }

        @Override
        public void setQuadTint(int tint) { }

        @Override
        public void setQuadOrientation(EnumFacing orientation) { }

        @Override
        public void setApplyDiffuseLighting(boolean diffuse) { }

        @Override
        public void setTexture(TextureAtlasSprite texture) { }

        @Override
        public void put(int element, float... data) {
            float[] to = copy[element];
            System.arraycopy(data, 0, to, 0, Math.min(data.length, 4));
            sum += to[0];
        }

    }

}
