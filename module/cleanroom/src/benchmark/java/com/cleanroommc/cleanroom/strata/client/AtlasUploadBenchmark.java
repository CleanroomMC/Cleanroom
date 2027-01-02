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

import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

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

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.settings.GameSettings;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static org.lwjgl.sdl.SDLError.SDL_GetError;
import static org.lwjgl.sdl.SDLInit.SDL_INIT_VIDEO;
import static org.lwjgl.sdl.SDLInit.SDL_Init;
import static org.lwjgl.sdl.SDLVideo.SDL_CreateWindow;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_PROFILE_COMPATIBILITY;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_CreateContext;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_MakeCurrent;
import static org.lwjgl.sdl.SDLVideo.SDL_GL_SetAttribute;
import static org.lwjgl.sdl.SDLVideo.SDL_GetCurrentVideoDriver;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_HIDDEN;
import static org.lwjgl.sdl.SDLVideo.SDL_WINDOW_OPENGL;

/**
 * Uploads a stitched atlas's first frame and its mipmaps, as {@code TextureMap.finishLoading} does, and waits on
 * {@code glFinish}.
 * Compares vanilla's per-sprite uploads with {@link AtlasUpload}. Needs a display.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 3)
@Measurement(iterations = 5, time = 3)
@Fork(1)
public class AtlasUploadBenchmark {

    private static final int LEVELS = AtlasStitchBenchmark.LEVELS;

    @Param({ "vanilla", "strata" }) public String path;
    @Param({ "3300", "20000" }) public int sprites;

    private List<TextureAtlasSprite> set;
    private int width;
    private int height;

    /**
     * Makes a GL context and the client's stand-in that {@code TextureUtil} needs.
     */
    static void createContext() {
        if (!SDL_Init(SDL_INIT_VIDEO)) {
            throw new IllegalStateException("this benchmark needs a display");
        }
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 3);
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 2);
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_COMPATIBILITY);
        long window = SDL_CreateWindow("", 1, 1, SDL_WINDOW_OPENGL | SDL_WINDOW_HIDDEN);
        if (window == 0) {
            throw new IllegalStateException("SDL_CreateWindow: " + SDL_GetError());
        }
        SDL_GL_MakeCurrent(window, SDL_GL_CreateContext(window));
        GL.createCapabilities();
        ImagineBreaker breaker = Index.get();
        Minecraft minecraft = breaker.allocate(Minecraft.class);
        breaker.set(minecraft, breaker.declaredField(Minecraft.class, "gameSettings"),
                breaker.allocate(GameSettings.class));
        breaker.set(null, breaker.declaredField(Minecraft.class, "instance"), minecraft);
    }

    @Setup
    public void setUp() {
        createContext();
        set = AtlasStitchBenchmark.sprites(sprites);
        Stitcher stitcher = AtlasStitchBenchmark.stitch(set);
        width = stitcher.getCurrentWidth();
        height = stitcher.getCurrentHeight();
        Random random = new Random(2);
        for (TextureAtlasSprite sprite : set) {
            int[][] levels = new int[LEVELS + 1][];
            for (int l = 0; l <= LEVELS; l++) {
                int[] pixels = new int[(sprite.getIconWidth() >> l) * (sprite.getIconHeight() >> l)];
                for (int p = 0; p < pixels.length; p++) {
                    pixels[p] = random.nextInt();
                }
                levels[l] = pixels;
            }
            List<int[][]> frames = new ArrayList<>();
            frames.add(levels);
            sprite.setFramesTextureData(frames);
        }

        int texture = TextureUtil.glGenTextures();
        TextureUtil.allocateTextureImpl(texture, LEVELS, width, height);
        System.out.printf("%n%d sprites on %dx%d, %s on %s%n", sprites, width, height,
                GL11.glGetString(GL11.GL_RENDERER), SDL_GetCurrentVideoDriver());
    }

    @Benchmark
    public void upload() {
        switch (path) {
            case "vanilla" -> {
                for (TextureAtlasSprite sprite : set) {
                    TextureUtil.uploadTextureMipmap(sprite.getFrameTextureData(0), sprite.getIconWidth(),
                            sprite.getIconHeight(), sprite.getOriginX(), sprite.getOriginY(), false, false);
                }
            }
            case "strata" -> AtlasUpload.upload(set, width, height, LEVELS);
            default -> throw new IllegalArgumentException(path);
        }
        GL11.glFinish();
    }

}
