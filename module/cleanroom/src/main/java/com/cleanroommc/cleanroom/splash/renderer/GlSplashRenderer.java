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

import com.cleanroommc.cleanroom.splash.SplashState;
import com.cleanroommc.cleanroom.splash.renderer.SplashLayout.Letterbox;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.list.ints.IntList;

import org.jspecify.annotations.Nullable;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;

/**
 * Draws the splash into the current GL context. {@link SplashScene} and {@link ReportView} place everything in layout
 * units from the top left, and a renderer brings the shaders, text and rects.
 *
 * @param <F> a font to draw with
 * @param <D> the Minecraft font as its loader prepares it
 */
public abstract class GlSplashRenderer<F, D> implements AutoCloseable {

    private static final String OPTIONS_BACKGROUND = "/assets/minecraft/textures/gui/options_background.png";

    final AsyncFontLoader<D> fontLoader;
    private final SplashScene<F> scene = new SplashScene<>(this);
    private final IntList textures = IntList.create();

    F fallback;
    F font;
    SplashPalette palette = SplashPalette.DARK;
    Letterbox view = Letterbox.of(SplashLayout.WIDTH, SplashLayout.HEIGHT);
    private Effect logo;
    private Effect icon;
    private @Nullable Effect tile;
    private int windowWidth;
    private int windowHeight;

    GlSplashRenderer(Path assetsDirectory, @Nullable String assetIndex, Function<byte[], D> prepare) {
        fontLoader = new AsyncFontLoader<>(assetsDirectory, assetIndex, prepare);
    }

    /**
     * Creates a texture and leaves it bound.
     */
    static int texture(int filter, int wrap) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrap);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrap);
        return texture;
    }

    private static void color(Effect effect, String uniform, int color, float amount) {
        effect.set(uniform, SplashPalette.red(color) * amount, SplashPalette.green(color) * amount,
                SplashPalette.blue(color) * amount);
    }

    /**
     * The calling thread draws next, with the context current on it.
     */
    public void attach() { }

    /**
     * Undoes {@link #attach()} once the calling thread stops drawing.
     */
    public void detach() { }

    /**
     * @param report drawn in place of the intro and status, or null
     */
    public final void render(int width, int height, SplashState state, SplashPalette palette,
            @Nullable ReportView report) {
        this.palette = palette;
        windowWidth = width;
        windowHeight = height;
        view = Letterbox.of(width, height);
        GL11.glViewport(view.x(), view.y(), view.width(), view.height());
        int background = palette.background();
        GL11.glClearColor(SplashPalette.red(background), SplashPalette.green(background),
                SplashPalette.blue(background), 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

        begin();
        if (tile != null) {
            cover(1);
        }
        if (report != null) {
            loadFont();
            report.draw(this);
        } else {
            scene.draw(state);
        }
        flush();
        end();
    }

    @Override
    public void close() throws IOException {
        fontLoader.close();
        for (int i = 0; i < textures.size(); i++) {
            GL11.glDeleteTextures(textures.get(i));
        }
        textures.clear();
    }

    /**
     * Loads the images and the shaders that draw them, with the Minecraft font on a thread of its own. The renderer's
     * own Java2D setup comes first, since the two would wait on each other.
     */
    final void load(Path gameDirectory) throws IOException {
        fontLoader.thread.start();
        int cube = texture(SplashImages.resource(SplashImages.LOGO), GL11.GL_LINEAR, GL12.GL_CLAMP_TO_EDGE);
        int custom = customIcon(gameDirectory.resolve("config").resolve("cleanroom_splash_icon.png"));
        logo = effect("logo_animation", "logoTexture", cube);
        icon = effect("icon", "logoTexture", custom == 0 ? cube : custom);
        icon.set("resolution", SplashLayout.WIDTH, SplashLayout.HEIGHT);
        icon.set("enableGlow", SplashLayout.ENABLE_GLOW ? 1 : 0);
        icon.set("clipCube", custom == 0 ? 1 : 0);
        if (SplashLayout.MINECRAFT_STYLE) {
            try {
                tile = effect("tile", "tile", texture(SplashImages.resource(OPTIONS_BACKGROUND), GL11.GL_NEAREST,
                                GL11.GL_REPEAT));
            } catch (IOException failure) {
                CleanroomLog.splash().warn("Could not load the options background, so the splash stays flat.", failure);
            }
        }
    }

    /**
     * Swaps in the Minecraft font once it has loaded.
     */
    final void loadFont() {
        if (font == fallback && fontLoader.isFinished()) {
            D data = fontLoader.take();
            F loaded = data == null ? null : createFont(data);
            if (loaded != null) {
                font = loaded;
            }
        }
    }

    final void logo(float progress) {
        logo.set("resolution", view.width(), view.height());
        logo.set("progress", progress);
        // The faces fly in from at most 0.12 of the logo's size away, and their glow fades out within 0.3
        float half = 0.8F * 0.4F * SplashLayout.HEIGHT;
        clip(SplashLayout.WIDTH / 2F - half, SplashLayout.HEIGHT / 2F - half, half * 2, half * 2);
        logo.draw();
        unclip();
    }

    final void icon(float x, float y, float size, float progress, float seconds) {
        icon.set("logoCenter", (x + size / 2F) / SplashLayout.WIDTH, 1F - (y + size / 2F) / SplashLayout.HEIGHT);
        icon.set("logoScale", size / SplashLayout.WIDTH, size / SplashLayout.HEIGHT);
        icon.set("progress", progress);
        icon.set("time", seconds);
        color(icon, "background", palette.background(), 1);
        color(icon, "glow", palette.glow(), 1);
        if (SplashLayout.ENABLE_GLOW) {
            clip(0, 0, SplashLayout.WIDTH, SplashLayout.HEIGHT);
        } else {
            // The icon rises 7 units into place and blurs at most 8 units past its edge
            float margin = 16;
            clip(x - margin, y - margin, size + margin * 2, size + margin * 2);
        }
        icon.draw();
        unclip();
    }

    /**
     * Covers the splash with its background at {@code opacity}, to draw it or fade content in or out. Minecraft's style
     * tiles the whole window as its screens do, 32 pixels per tile at the GUI scale the window would get.
     */
    final void cover(float opacity) {
        int background = palette.background();
        if (tile == null) {
            rect(0, 0, SplashLayout.WIDTH, SplashLayout.HEIGHT, 0, SplashPalette.alpha(background, opacity));
            return;
        }
        flush();
        float size = 32 * Math.max(1, Math.min(windowWidth / 320, windowHeight / 240));
        tile.set("tiles", windowWidth / size, windowHeight / size);
        color(tile, "tint", background, opacity);
        tile.set("opacity", opacity);
        GL11.glViewport(0, 0, windowWidth, windowHeight);
        tile.draw();
        GL11.glViewport(view.x(), view.y(), view.width(), view.height());
    }

    /**
     * Limits drawing to a rect until {@link #unclip()}.
     */
    final void clip(float x, float y, float width, float height) {
        flush();
        float scale = view.scale();
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(view.x() + (int) Math.floor(x * scale),
                view.y() + (int) Math.floor((SplashLayout.HEIGHT - y - height) * scale),
                (int) Math.ceil(width * scale) + 1, (int) Math.ceil(height * scale) + 1);
    }

    final void unclip() {
        flush();
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
    }

    final float width(String text, float size) {
        return width(font, text, size);
    }

    abstract float width(F font, String text, float size);

    final void text(String text, float x, float y, float size, int color) {
        text(font, text, x, y, size, color);
    }

    abstract void text(F font, String text, float x, float y, float size, int color);

    abstract void rect(float x, float y, float width, float height, float radius, int color);

    /**
     * @param name    the fragment shader, which writes premultiplied color
     * @param sampler the uniform that reads {@code texture}
     */
    abstract Effect effect(String name, String sampler, int texture) throws IOException;

    /**
     * @return null to keep the fallback
     */
    abstract @Nullable F createFont(D data);

    /**
     * Prepares {@code text} ahead of the frames that animate it.
     */
    void warmUp(F font, String text) { }

    void begin() { }

    /**
     * Draws whatever the renderer has batched.
     */
    void flush() { }

    void end() { }

    private int customIcon(Path file) {
        if (Files.isRegularFile(file)) {
            try {
                return texture(Files.readAllBytes(file), GL11.GL_LINEAR, GL12.GL_CLAMP_TO_EDGE);
            } catch (IOException failure) {
                CleanroomLog.splash().warn("Could not load custom splash icon {}.", file, failure);
            }
        }
        return 0;
    }

    private int texture(byte[] bytes, int filter, int wrap) throws IOException {
        return SplashImages.decode(bytes, (pixels, width, height) -> {
            int texture = texture(filter, wrap);
            textures.add(texture);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0, GL11.GL_RGBA,
                    GL11.GL_UNSIGNED_BYTE, pixels);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            return texture;
        });
    }

    /**
     * A shader that draws one image.
     */
    interface Effect {

        void set(String uniform, float... values);

        /**
         * Draws over the whole viewport.
         */
        void draw();

    }

}
