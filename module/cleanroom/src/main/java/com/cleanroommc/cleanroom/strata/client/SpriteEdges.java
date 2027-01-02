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

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.EnumFacing;

import java.util.Arrays;
import java.util.BitSet;

/**
 * Finds the side faces of an item sprite, where its opaque pixels meet transparent ones in any frame. Each face
 * direction is one bit per pixel, so whole runs are found a word at a time.
 */
public final class SpriteEdges {

    private SpriteEdges() { }

    /**
     * Hands out {@code UP} and {@code DOWN} faces by row, then {@code WEST} and {@code EAST} faces by column. Without
     * translucent pixels one face covers a line, gaps and all.
     */
    public static void forEach(TextureAtlasSprite sprite, Edge edge) {
        int width = sprite.getIconWidth();
        int height = sprite.getIconHeight();
        int words = width + 63 >> 6;
        long[] up = new long[height * words];
        long[] down = new long[height * words];
        long[] west = new long[height * words];
        long[] east = new long[height * words];
        long[] row = new long[words];
        long[] above = new long[words];
        boolean translucent = false;
        for (int frame = 0; frame < sprite.getFrameCount(); frame++) {
            int[] pixels = sprite.getFrameTextureData(frame)[0];
            Arrays.fill(above, 0);
            // The row past the last one is transparent
            for (int v = 0; v <= height; v++) {
                Arrays.fill(row, 0);
                if (v < height) {
                    // The image's rows run the other way
                    int start = (height - 1 - v) * width;
                    for (int u = 0; u < width; u++) {
                        int alpha = pixels[start + u] >>> 24;
                        if (alpha / 255F > 0.1F) {
                            // A long shift only uses the low 6 bits of u
                            row[u >> 6] |= 1L << u;
                            translucent |= alpha < 255;
                        }
                    }
                }
                for (int word = 0; word < words; word++) {
                    long bits = row[word];
                    if (v < height) {
                        // The pixels shifted by one, with the bit that crosses over from the next word
                        // An opaque pixel has a face where its neighbor is clear
                        long before = bits << 1 | (word > 0 ? row[word - 1] >>> 63 : 0);
                        long after = bits >>> 1 | (word + 1 < words ? row[word + 1] << 63 : 0);
                        west[v * words + word] |= bits & ~before;
                        east[v * words + word] |= bits & ~after;
                        up[v * words + word] |= bits & ~above[word];
                    }
                    if (v > 0) {
                        down[(v - 1) * words + word] |= above[word] & ~bits;
                    }
                }
                long[] swap = above;
                above = row;
                row = swap;
            }
        }
        // Item models have always stored faces in rows a height apart, so wider sprites read the next row's past it
        if (width > height) {
            up = overlap(up, width, height);
            down = overlap(down, width, height);
            west = overlap(west, width, height);
            east = overlap(east, width, height);
        }
        faces(EnumFacing.UP, up, width, translucent, edge);
        faces(EnumFacing.DOWN, down, width, translucent, edge);
        faces(EnumFacing.WEST, columns(west, width, height), height, translucent, edge);
        faces(EnumFacing.EAST, columns(east, width, height), height, translucent, edge);
    }

    private static long[] overlap(long[] rows, int width, int height) {
        int words = width + 63 >> 6;
        BitSet flat = new BitSet();
        for (int v = 0; v < height; v++) {
            for (int u = 0; u < width; u++) {
                if ((rows[v * words + (u >> 6)] & 1L << u) != 0) {
                    flat.set(v * height + u);
                }
            }
        }
        long[] overlapped = new long[rows.length];
        for (int v = 0; v < height; v++) {
            for (int u = 0; u < width; u++) {
                if (flat.get(v * height + u)) {
                    overlapped[v * words + (u >> 6)] |= 1L << u;
                }
            }
        }
        return overlapped;
    }

    // Turns rows into columns, one set bit at a time
    private static long[] columns(long[] rows, int width, int height) {
        int words = width + 63 >> 6;
        int columnWords = height + 63 >> 6;
        long[] columns = new long[width * columnWords];
        for (int i = 0; i < rows.length; i++) {
            int v = i / words;
            for (long bits = rows[i]; bits != 0; bits &= bits - 1) {
                int u = i % words * 64 + Long.numberOfTrailingZeros(bits);
                columns[u * columnWords + (v >> 6)] |= 1L << v;
            }
        }
        return columns;
    }

    private static void faces(EnumFacing facing, long[] lines, int length, boolean translucent, Edge edge) {
        int words = length + 63 >> 6;
        boolean column = facing.getAxis() == EnumFacing.Axis.X;
        int past = facing == EnumFacing.DOWN || facing == EnumFacing.EAST ? 1 : 0;
        for (int line = 0; line * words < lines.length; line++) {
            int offset = line * words;
            int start = next(lines, offset, 0, length, true);
            while (start < length) {
                int end = next(lines, offset, start, length, false);
                int following = next(lines, offset, end, length, true);
                while (!translucent && following < length) {
                    end = next(lines, offset, following, length, false);
                    following = next(lines, offset, end, length, true);
                }
                edge.accept(facing, column ? line + past : start, column ? start : line + past, end - start);
                start = following;
            }
        }
    }

    // The first set, or clear, bit at or after from in the line at offset, else length
    private static int next(long[] lines, int offset, int from, int length, boolean set) {
        while (from < length) {
            long word = lines[offset + (from >> 6)];
            long left = (set ? word : ~word) >>> from;
            if (left != 0) {
                return Math.min(length, from + Long.numberOfTrailingZeros(left));
            }
            from = (from | 63) + 1;
        }
        return length;
    }

    @FunctionalInterface
    public interface Edge {

        /**
         * A face {@code size} pixels long from {@code u, v}, running along {@code u} for {@code UP} and {@code DOWN} and
         * along {@code v} otherwise. {@code DOWN} and {@code EAST} faces sit one pixel past the one they belong to.
         */
        void accept(EnumFacing facing, int u, int v, int size);

    }

}
