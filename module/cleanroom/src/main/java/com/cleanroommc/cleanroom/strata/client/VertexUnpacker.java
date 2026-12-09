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

import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraftforge.client.model.pipeline.LightUtil;

/**
 * {@link LightUtil#unpack} with each element's offset and type worked out once per format. Elements that sit inside one
 * int, and aligned floats, read straight from their int. The rest go through {@link LightUtil#unpack}.
 */
public final class VertexUnpacker {

    private static final byte GENERIC = 0;
    private static final byte FLOAT = 1;
    private static final byte UBYTE = 2;
    private static final byte BYTE = 3;
    private static final byte USHORT = 4;
    private static final byte SHORT = 5;

    private final VertexFormat format;
    private final int stride;
    private final byte[] kinds;
    private final int[] words;
    private final int[] shifts;
    private final int[] counts;

    public VertexUnpacker(VertexFormat format) {
        this.format = format;
        this.stride = format.getIntegerSize();
        int elements = format.getElementCount();
        this.kinds = new byte[elements];
        this.words = new int[elements];
        this.shifts = new int[elements];
        this.counts = new int[elements];
        for (int e = 0; e < elements; e++) {
            VertexFormatElement element = format.getElement(e);
            int offset = format.getOffset(e);
            words[e] = offset >> 2;
            shifts[e] = (offset & 3) * 8;
            counts[e] = element.getElementCount();
            if (format.getSize() % 4 != 0) {
                continue;
            }
            boolean inOneInt = (offset & 3) + element.getSize() <= 4;
            kinds[e] = switch (element.getType()) {
                case FLOAT -> (offset & 3) == 0 ? FLOAT : GENERIC;
                case UBYTE -> inOneInt ? UBYTE : GENERIC;
                case BYTE -> inOneInt ? BYTE : GENERIC;
                case USHORT -> inOneInt ? USHORT : GENERIC;
                case SHORT -> inOneInt ? SHORT : GENERIC;
                default -> GENERIC;
            };
        }
    }

    /**
     * @param to at least 4 long. Components past the element's count read as 0
     */
    public void unpack(int[] from, float[] to, int v, int e) {
        int count = counts[e];
        int word = v * stride + words[e];
        switch (kinds[e]) {
            case FLOAT -> {
                for (int i = 0; i < 4; i++) {
                    to[i] = i < count ? Float.intBitsToFloat(from[word + i]) : 0;
                }
            }
            case UBYTE -> {
                int bits = from[word] >>> shifts[e];
                for (int i = 0; i < 4; i++) {
                    to[i] = i < count ? (float) ((bits >>> (8 * i)) & 0xFF) / 0xFF : 0;
                }
            }
            case BYTE -> {
                int bits = from[word] >>> shifts[e];
                for (int i = 0; i < 4; i++) {
                    to[i] = i < count ? ((float) (byte) (bits >>> (8 * i))) / 0x7F : 0;
                }
            }
            case USHORT -> {
                int bits = from[word] >>> shifts[e];
                for (int i = 0; i < 4; i++) {
                    to[i] = i < count ? (float) ((bits >>> (16 * i)) & 0xFFFF) / 0xFFFF : 0;
                }
            }
            case SHORT -> {
                int bits = from[word] >>> shifts[e];
                for (int i = 0; i < 4; i++) {
                    to[i] = i < count ? ((float) (short) (bits >>> (16 * i))) / 0x7FFF : 0;
                }
            }
            default -> LightUtil.unpack(from, to, format, v, e);
        }
    }

}
