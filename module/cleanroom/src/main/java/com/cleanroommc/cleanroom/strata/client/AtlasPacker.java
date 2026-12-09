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

import com.cleanroommc.cleanroom.util.CleanroomLog;

import net.minecraft.client.renderer.StitcherException;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.math.MathHelper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * Packs {@link Stitcher}'s sprites in linear time after a sort.
 * <p>
 * Square power-of-two sprites go first, largest first. Each row is a run of cells as tall as the row's first sprite,
 * and sprites fill each cell in Morton order, so they leave no gaps. Every other sprite goes last, first fit by
 * decreasing height, into shelves under the rows and into the tail of the last row.
 * <p>
 * The atlas starts as the smallest power-of-two square that holds the total area and doubles in width until its
 * height is no larger. Sprites are never rotated.
 */
public final class AtlasPacker {

    private AtlasPacker() { }

    public static Packed pack(Collection<Stitcher.Holder> holders, int maxWidth, int maxHeight) {
        List<Stitcher.Holder> regular = new ArrayList<>();
        List<Stitcher.Holder> irregular = new ArrayList<>();
        long area = 0;
        int widest = 0;
        for (Stitcher.Holder holder : holders) {
            // Holder turns tall sprites sideways, but initSprite and the upload both ignore it
            if (holder.isRotated()) {
                holder.rotate();
            }
            int width = holder.getWidth();
            int height = holder.getHeight();
            (width == height && Integer.bitCount(width) == 1 ? regular : irregular).add(holder);
            area += (long) width * height;
            widest = Math.max(widest, width);
        }
        Stitcher.Holder[] order = new Stitcher.Holder[regular.size() + irregular.size()];
        Stitcher.Holder[] sorted = regular.toArray(new Stitcher.Holder[0]);
        Arrays.sort(sorted);
        System.arraycopy(sorted, 0, order, 0, sorted.length);
        sorted = irregular.toArray(new Stitcher.Holder[0]);
        Arrays.sort(sorted);
        System.arraycopy(sorted, 0, order, regular.size(), sorted.length);

        int[] x = new int[order.length];
        int[] y = new int[order.length];
        int width = MathHelper.smallestEncompassingPowerOfTwo(Math.max((int) Math.ceil(Math.sqrt(area)), widest));
        while (true) {
            if (width > maxWidth) {
                throw unfit(order, widestHolder(order));
            }
            int height = MathHelper.smallestEncompassingPowerOfTwo(place(order, regular.size(), width, x, y));
            if (height <= maxHeight && (height <= width || width == maxWidth)) {
                List<TextureAtlasSprite> sprites = new ArrayList<>(order.length);
                for (int i = 0; i < order.length; i++) {
                    TextureAtlasSprite sprite = order[i].getAtlasSprite();
                    sprite.initSprite(width, height, x[i], y[i], false);
                    sprites.add(sprite);
                }
                return new Packed(width, height, sprites);
            }
            // It can't grow wider, so name the first sprite past the bottom
            if (width == maxWidth) {
                for (int i = 0; i < order.length; i++) {
                    if (y[i] + order[i].getHeight() > maxHeight) {
                        throw unfit(order, order[i]);
                    }
                }
            }
            width <<= 1;
        }
    }

    /**
     * Places every sprite at {@code width} and returns the bottom of the lowest one.
     */
    private static int place(Stitcher.Holder[] order, int regular, int width, int[] x, int[] y) {
        int rowY = 0;
        int rowHeight = 0;
        int cellX = 0;
        int cellFill = 0;
        for (int i = 0; i < regular; i++) {
            int side = order[i].getWidth();
            if (rowHeight == 0) {
                rowHeight = side;
            } else if (cellFill == rowHeight * rowHeight) {
                // The cell is full, so go to the next one, or to a new row
                cellX += rowHeight;
                cellFill = 0;
                if (cellX == width) {
                    rowY += rowHeight;
                    rowHeight = side;
                    cellX = 0;
                }
            }
            // `cellFill` counts the pixels used in the cell
            // In Morton order its even bits are x and its odd bits y
            x[i] = cellX + compact(cellFill);
            y[i] = rowY + compact(cellFill >>> 1);
            cellFill += side * side;
        }

        int count = order.length - regular;
        int[] shelfX = new int[count + 1];
        int[] shelfY = new int[count + 1];
        int[] shelfHeight = new int[count + 1];
        int shelves = 0;
        int bottom = rowY + rowHeight;
        // What is left of the last row is the first shelf
        if (rowHeight > 0 && cellX + rowHeight < width) {
            shelfX[0] = cellX + rowHeight;
            shelfY[0] = rowY;
            shelfHeight[0] = rowHeight;
            shelves = 1;
        }
        for (int i = regular; i < order.length; i++) {
            int w = order[i].getWidth();
            int h = order[i].getHeight();
            int shelf = 0;
            while (shelf < shelves && (shelfX[shelf] + w > width || shelfHeight[shelf] < h)) {
                shelf++;
            }
            if (shelf == shelves) {
                shelfX[shelf] = 0;
                shelfY[shelf] = bottom;
                shelfHeight[shelf] = h;
                shelves++;
                bottom += h;
            }
            x[i] = shelfX[shelf];
            y[i] = shelfY[shelf];
            shelfX[shelf] += w;
        }
        return bottom;
    }

    /**
     * The even bits of {@code morton}, packed together.
     */
    private static int compact(int morton) {
        int bits = morton & 0x55555555;
        bits = (bits | (bits >>> 1)) & 0x33333333;
        bits = (bits | (bits >>> 2)) & 0x0F0F0F0F;
        bits = (bits | (bits >>> 4)) & 0x00FF00FF;
        return (bits | (bits >>> 8)) & 0x0000FFFF;
    }

    private static Stitcher.Holder widestHolder(Stitcher.Holder[] order) {
        Stitcher.Holder widest = order[0];
        for (Stitcher.Holder holder : order) {
            if (holder.getWidth() > widest.getWidth()) {
                widest = holder;
            }
        }
        return widest;
    }

    private static StitcherException unfit(Stitcher.Holder[] order, Stitcher.Holder holder) {
        String message = String.format("Unable to fit: %s - size: %dx%d - Maybe try a lowerresolution resourcepack?",
                holder.getAtlasSprite().getIconName(), holder.getAtlasSprite().getIconWidth(),
                holder.getAtlasSprite().getIconHeight());
        CleanroomLog.strata().info(message);
        for (Stitcher.Holder each : order) {
            CleanroomLog.strata().info("  {}", each);
        }
        return new StitcherException(holder, message);
    }

    public record Packed(int width, int height, List<TextureAtlasSprite> sprites) { }

}
