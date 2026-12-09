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

import com.cleanroommc.cleanroom.boot.util.Parallelism;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.system.MemoryUtil;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * Uploads a stitched atlas's first frames in row bands rather than one call per sprite and mip.
 * <p>
 * Each worker zeroes its share of a band's rows and copies every sprite's pixels in them. Two bands alternate, so the
 * workers fill the next while the client thread uploads the current. A mod's sprite class may build its frames when
 * asked, so the client thread copies those sprites. Filter and wrap are set once, to what vanilla's last call would
 * leave. A sprite whose frame data doesn't cover its size at every level stays with vanilla's upload,
 * which reports it.
 */
public final class AtlasUpload {

    /**
     * 4 MiB per band. Small bands keep the first fill short, which the client thread can't overlap with an upload.
     */
    private static final int BAND_PIXELS = 1 << 20;

    private AtlasUpload() { }

    /**
     * Uploads every sprite it can to the bound texture, on the client thread.
     *
     * @param sprites the stitched sprites, each at its origin
     * @param width   the atlas width
     * @param height  the atlas height
     * @param levels  the mipmap levels allocated
     * @return the sprites it uploaded
     */
    public static ObjSet<TextureAtlasSprite> upload(List<TextureAtlasSprite> sprites, int width, int height,
            int levels) {
        ObjSet<TextureAtlasSprite> uploaded = ObjSet.identity();
        // Vanilla recolors pixels for anaglyph as it uploads, so it keeps the whole atlas
        if (Minecraft.getMinecraft().gameSettings.anaglyph) {
            return uploaded;
        }
        List<TextureAtlasSprite> plain = new ArrayList<>(sprites.size());
        List<TextureAtlasSprite> custom = new ArrayList<>();
        for (TextureAtlasSprite sprite : sprites) {
            if (fits(sprite, width, height, levels)) {
                (sprite.getClass() == TextureAtlasSprite.class ? plain : custom).add(sprite);
                uploaded.add(sprite);
            }
        }
        if (uploaded.isEmpty()) {
            return uploaded;
        }

        List<Band> bands = new ArrayList<>();
        // Cuts every mip level into bands of rows that fit one buffer
        int[] levelBandStart = new int[levels + 1];
        int[] levelRows = new int[levels + 1];
        int[] levelHeights = new int[levels + 1];
        int capacity = 0;
        for (int level = 0; level <= levels; level++) {
            int levelWidth = width >> level;
            int levelHeight = height >> level;
            if (levelWidth == 0 || levelHeight == 0) {
                break;
            }
            int rows = Math.clamp(BAND_PIXELS / levelWidth, 1, levelHeight);
            levelBandStart[level] = bands.size();
            levelRows[level] = rows;
            levelHeights[level] = levelHeight;
            capacity = Math.max(capacity, levelWidth * rows);
            for (int top = 0; top < levelHeight; top += rows) {
                bands.add(new Band(level, levelWidth, top, Math.min(rows, levelHeight - top)));
            }
        }

        // Bucket plain sprites by overlapping band so workers skip sprites outside the band
        @SuppressWarnings("unchecked") List<TextureAtlasSprite>[] plainByBand = new List[bands.size()];
        for (int i = 0; i < plainByBand.length; i++) {
            plainByBand[i] = new ArrayList<>();
        }
        for (TextureAtlasSprite sprite : plain) {
            int[][] data = sprite.getFrameTextureData(0);
            for (int level = 0; level < data.length && level <= levels; level++) {
                int levelHeight = levelHeights[level];
                int spriteWidth = sprite.getIconWidth() >> level;
                int spriteHeight = sprite.getIconHeight() >> level;
                if (levelHeight == 0 || spriteWidth == 0 || spriteHeight == 0) {
                    break;
                }
                int y = sprite.getOriginY() >> level;
                int rows = levelRows[level];
                int firstBand = y / rows;
                int lastBand = Math.min((y + spriteHeight - 1) / rows, (levelHeight - 1) / rows);
                int base = levelBandStart[level];
                for (int b = firstBand; b <= lastBand; b++) {
                    plainByBand[base + b].add(sprite);
                }
            }
        }

        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                levels > 0 ? GL11.GL_NEAREST_MIPMAP_LINEAR : GL11.GL_NEAREST);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);

        int alignment = GlStateManager.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        int rowLength = GlStateManager.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int skipRows = GlStateManager.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int skipPixels = GlStateManager.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        // Bands have no padding, so any offsets a mod left set would skew them
        unpack(4, 0, 0, 0);

        int threads = Parallelism.serial() ? 1 : Parallelism.threads();
        ExecutorService executor = null;
        IntBuffer[] staging = new IntBuffer[2];
        try {
            staging[0] = MemoryUtil.memAllocInt(capacity);
            if (threads == 1) {
                for (int i = 0; i < bands.size(); i++) {
                    Band band = bands.get(i);
                    clear(staging[0], band, band.top(), band.top() + band.rows());
                    copy(plainByBand[i], staging[0], band, band.top(), band.top() + band.rows());
                    copy(custom, staging[0], band, band.top(), band.top() + band.rows());
                    band.upload(staging[0]);
                }
            } else {
                staging[1] = MemoryUtil.memAllocInt(capacity);
                executor = Parallelism.pool("cleanroom-strata-upload", threads);
                List<Future<?>> filling = fill(executor, threads, plainByBand[0], staging[0], bands.getFirst());
                for (int i = 0; i < bands.size(); i++) {
                    filling.forEach(task -> Parallelism.join(task, "A sprite failed to upload"));
                    if (i + 1 < bands.size()) {
                        // Workers fill the other buffer while this band uploads
                        filling = fill(executor, threads, plainByBand[i + 1], staging[(i + 1) & 1], bands.get(i + 1));
                    }
                    Band band = bands.get(i);
                    copy(custom, staging[i & 1], band, band.top(), band.top() + band.rows());
                    band.upload(staging[i & 1]);
                }
            }
        } finally {
            if (executor != null) {
                executor.close();
            }
            for (IntBuffer buffer : staging) {
                MemoryUtil.memFree(buffer);
            }
            unpack(alignment, rowLength, skipRows, skipPixels);
        }
        return uploaded;
    }

    private static void unpack(int alignment, int rowLength, int skipRows, int skipPixels) {
        GlStateManager.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
        GlStateManager.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
        GlStateManager.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
        GlStateManager.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, skipPixels);
    }

    /**
     * Whether vanilla's upload of {@code sprite} would read only within its frame data and write only within the atlas.
     */
    private static boolean fits(TextureAtlasSprite sprite, int width, int height, int levels) {
        if (sprite.getFrameCount() == 0) {
            return false;
        }
        int[][] data = sprite.getFrameTextureData(0);
        if (data == null
                || sprite.getOriginX() + sprite.getIconWidth() > width
                || sprite.getOriginY() + sprite.getIconHeight() > height) {
            return false;
        }
        for (int level = 0; level < data.length && level <= levels; level++) {
            int spriteWidth = sprite.getIconWidth() >> level;
            int spriteHeight = sprite.getIconHeight() >> level;
            if (spriteWidth <= 0 || spriteHeight <= 0) {
                break;
            }
            if (data[level] == null || data[level].length < spriteWidth * spriteHeight) {
                return false;
            }
        }
        return true;
    }

    private static List<Future<?>> fill(ExecutorService executor, int threads, List<TextureAtlasSprite> sprites,
            IntBuffer staging, Band band) {
        int slice = Math.ceilDiv(band.rows(), threads);
        List<Future<?>> tasks = new ArrayList<>(threads);
        for (int from = band.top(); from < band.top() + band.rows(); from += slice) {
            int start = from;
            int end = Math.min(from + slice, band.top() + band.rows());
            tasks.add(executor.submit(() -> {
                clear(staging, band, start, end);
                copy(sprites, staging, band, start, end);
            }));
        }
        return tasks;
    }

    /**
     * Zeroes rows {@code [from, to)} of {@code band} in {@code staging}.
     */
    private static void clear(IntBuffer staging, Band band, int from, int to) {
        int stride = band.width();
        MemoryUtil.memSet(MemoryUtil.memAddress0(staging) + 4L * (from - band.top()) * stride, 0,
                4L * (to - from) * stride);
    }

    /**
     * Copies every sprite's pixels in rows {@code [from, to)} of {@code band} to {@code staging}.
     */
    private static void copy(List<TextureAtlasSprite> sprites, IntBuffer staging, Band band, int from, int to) {
        int level = band.level();
        int stride = band.width();
        for (TextureAtlasSprite sprite : sprites) {
            int[][] data = sprite.getFrameTextureData(0);
            int width = sprite.getIconWidth() >> level;
            int height = sprite.getIconHeight() >> level;
            if (level >= data.length || width == 0 || height == 0) {
                continue;
            }
            int x = sprite.getOriginX() >> level;
            int y = sprite.getOriginY() >> level;
            int[] pixels = data[level];
            for (int row = Math.max(y, from), end = Math.min(y + height, to); row < end; row++) {
                staging.put((row - band.top()) * stride + x, pixels, (row - y) * width, width);
            }
        }
    }

    private record Band(int level, int width, int top, int rows) {

        void upload(IntBuffer staging) {
            GlStateManager.glTexSubImage2D(GL11.GL_TEXTURE_2D, level, 0, top, width, rows, GL12.GL_BGRA,
                    GL12.GL_UNSIGNED_INT_8_8_8_8_REV, MemoryUtil.memIntBuffer(MemoryUtil.memAddress0(staging),
                            width * rows));
        }

    }

}
