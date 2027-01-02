/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.splash.renderer;

import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

public final class SplashImages {

    public static final String LOGO = "/assets/cleanroom/icon.png";

    private SplashImages() { }

    public static byte[] resource(String path) throws IOException {
        try (InputStream input = SplashImages.class.getResourceAsStream(path)) {
            if (input == null) {
                throw new IOException("Missing splash resource " + path);
            }
            return input.readAllBytes();
        }
    }

    /**
     * Decodes an image to RGBA, 8 bits each, which {@code reader} may read until it returns.
     */
    public static <T> T decode(byte[] bytes, Reader<T> reader) throws IOException {
        ByteBuffer encoded = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            ByteBuffer pixels = STBImage.stbi_load_from_memory(encoded, width, height, stack.mallocInt(1),
                    STBImage.STBI_rgb_alpha);
            if (pixels == null) {
                throw new IOException("Could not decode a splash image: " + STBImage.stbi_failure_reason());
            }
            try {
                return reader.read(pixels, width.get(0), height.get(0));
            } finally {
                STBImage.stbi_image_free(pixels);
            }
        } finally {
            MemoryUtil.memFree(encoded);
        }
    }

    @FunctionalInterface
    public interface Reader<T> {

        T read(ByteBuffer pixels, int width, int height);

    }

}
