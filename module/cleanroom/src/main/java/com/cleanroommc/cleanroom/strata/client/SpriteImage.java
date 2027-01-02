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

import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import javax.imageio.ImageIO;

/**
 * A sprite's PNG as ARGB pixels, for {@code TextureAtlasSprite.loadSpriteFrames}.
 * <p>
 * {@code stb} decodes about 5 times faster than ImageIO. It only takes the PNGs it decodes to the same pixels, which are the
 * RGB, palette and RGBA ones of up to 8 bits. ImageIO converts grey and 16 bit PNGs through their colour spaces, so
 * those stay with ImageIO.
 */
public record SpriteImage(int width, int height, int[] argb) {

    private static final long PNG_SIGNATURE = 0x89504E470D0A1A0AL;
    private static final int IHDR = 0x49484452;
    private static final int STACK_LIMIT = 32_768;
    private static final VarHandle LONG_BE = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT_BE = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);

    public static SpriteImage read(InputStream input) throws IOException {
        byte[] bytes;
        try (input) {
            bytes = input.readAllBytes();
        }
        if (stbDecodes(bytes)) {
            SpriteImage image = stb(bytes);
            if (image != null) {
                return image;
            }
        }
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) {
            throw new IOException("Not an image");
        }
        int[] argb = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        return new SpriteImage(image.getWidth(), image.getHeight(), argb);
    }

    private static boolean stbDecodes(byte[] png) {
        if (png.length < 26 || (long) LONG_BE.get(png, 0) != PNG_SIGNATURE || (int) INT_BE.get(png, 12) != IHDR) {
            return false;
        }
        int depth = png[24];
        int colour = png[25];
        return (depth == 1 || depth == 2 || depth == 4 || depth == 8) && (colour == 2 || colour == 3 || colour == 6);
    }

    private static SpriteImage stb(byte[] png) {
        ByteBuffer heap = png.length <= STACK_LIMIT ? null : MemoryUtil.memAlloc(png.length);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer buffer = (heap != null ? heap : stack.malloc(png.length)).put(png).flip();
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            IntBuffer channels = stack.mallocInt(1);
            ByteBuffer rgba = STBImage.stbi_load_from_memory(buffer, width, height, channels, 4);
            if (rgba == null) {
                return null;
            }
            try {
                int[] argb = new int[width.get(0) * height.get(0)];
                rgba.asIntBuffer().get(argb);
                // LWJGL buffers are little-endian, so RGBA bytes read as ABGR and only red and blue swap
                for (int i = 0; i < argb.length; i++) {
                    int abgr = argb[i];
                    argb[i] = abgr & 0xFF00FF00 | abgr >>> 16 & 0xFF | (abgr & 0xFF) << 16;
                }
                return new SpriteImage(width.get(0), height.get(0), argb);
            } finally {
                STBImage.stbi_image_free(rgba);
            }
        } finally {
            if (heap != null) {
                MemoryUtil.memFree(heap);
            }
        }
    }

}
