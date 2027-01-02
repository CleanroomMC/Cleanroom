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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.list.ints.IntList;

import org.apache.commons.io.IOUtils;
import org.jspecify.annotations.Nullable;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Draws the splash on any context from GL 2.0 up, macOS's legacy 2.1 and core profiles included, and when
 * {@link SdlSplashRenderer} fails. GLSL draws the logo, icon and bars. Java2D rasterizes each line of text into a strip
 * texture once, the first frame it shows.
 */
public final class RasterSplashRenderer extends GlSplashRenderer<Font, Font> {

    private static final String SHADERS = "/assets/cleanroom/shaders/gl21/";
    /**
     * Kirino puts the baseline below a line's top by the tallest Latin letter, 7 of the font's 12 pixels, and 5% more.
     */
    private static final float BASELINE = 7.35F / 12;
    /**
     * The Minecraft font's cap height in ems.
     */
    private static final float CAP_HEIGHT = 7F / 12;
    // Antialiased with fractional advances, as kirino lays text out
    private static final FontRenderContext TEXT = new FontRenderContext(null, true, true);

    private final IntList programs = IntList.create();
    private final float fallbackScale;

    private Map<StripKey, Strip> strips = new HashMap<>();
    private Map<StripKey, Strip> drawn = new HashMap<>();
    private Program rects;
    private Program glyphs;
    private int vertexArray;
    private int vertices;

    public RasterSplashRenderer(Path gameDirectory, Path assetsDirectory, @Nullable String assetIndex)
            throws IOException {
        super(assetsDirectory, assetIndex, bytes -> {
            try {
                return Font.createFont(Font.TRUETYPE_FONT, new ByteArrayInputStream(bytes));
            } catch (FontFormatException | IOException failure) {
                throw new IllegalStateException("Could not read the Minecraft font.", failure);
            }
        });
        CleanroomLog.splash().info("Splash Screen Backend: SDL + GL21 raster");

        fallback = new Font(Font.SANS_SERIF, Font.PLAIN, 1);
        Rectangle capital = fallback.deriveFont(100F).createGlyphVector(TEXT, "H").getPixelBounds(TEXT, 0, 0);
        fallbackScale = capital.height > 0 ? CAP_HEIGHT * 100 / capital.height : 1;
        font = fallback;

        try {
            if (GL.getCapabilities().OpenGL30) {
                vertexArray = GL30.glGenVertexArrays();
            }
            vertices = GL15.glGenBuffers();
            load(gameDirectory);
            rects = new Program("rect", 0);
            glyphs = new Program("text", 0);
        } catch (Throwable failure) {
            IOUtils.closeQuietlySuppress(this::close, failure);
            throw failure;
        }
    }

    private static String shader(String name) throws IOException {
        return new String(SplashImages.resource(SHADERS + name), StandardCharsets.UTF_8);
    }

    private static int program(String vertex, String fragment) {
        int program = GL20.glCreateProgram();
        int vertexShader = compile(GL20.GL_VERTEX_SHADER, vertex);
        int fragmentShader = compile(GL20.GL_FRAGMENT_SHADER, fragment);
        GL20.glAttachShader(program, vertexShader);
        GL20.glAttachShader(program, fragmentShader);
        GL20.glBindAttribLocation(program, 0, "vertex");
        GL20.glLinkProgram(program);
        GL20.glDetachShader(program, vertexShader);
        GL20.glDetachShader(program, fragmentShader);
        GL20.glDeleteShader(vertexShader);
        GL20.glDeleteShader(fragmentShader);
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetProgramInfoLog(program);
            GL20.glDeleteProgram(program);
            throw new IllegalStateException("Could not link a splash shader: " + log);
        }
        return program;
    }

    /**
     * Core contexts have neither GLSL 1.20 nor alpha textures.
     */
    private static boolean core() {
        return GL.getCapabilities().OpenGL32
                && (GL11.glGetInteger(GL32.GL_CONTEXT_PROFILE_MASK) & GL32.GL_CONTEXT_CORE_PROFILE_BIT) != 0;
    }

    private static int compile(int type, String source) {
        if (core()) {
            boolean vertex = type == GL20.GL_VERTEX_SHADER;
            source = source.replace("#version 120", vertex ? "#version 150" : "#version 150\nout vec4 fragColor;")
                    .replace("attribute ", "in ")
                    .replace("varying ", vertex ? "out " : "in ")
                    .replace("gl_FragColor", "fragColor")
                    .replace("texture2D(glyphs, TexUV).a", "texture(glyphs, TexUV).r")
                    .replace("texture2D(", "texture(");
        }
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(shader);
            GL20.glDeleteShader(shader);
            throw new IllegalStateException("Could not compile a splash shader: " + log);
        }
        return shader;
    }

    private static Strip raster(StripKey key) {
        GlyphVector glyphs = key.glyphs();
        float advance = StripKey.advance(glyphs);
        Rectangle bounds = glyphs.getPixelBounds(TEXT, 0, 0);
        if (bounds.isEmpty()) {
            return new Strip(0, 0, 0, 0, 0, advance);
        }

        // A pixel of padding around the ink, which the pixel bounds can round into
        int width = bounds.width + 2;
        int height = bounds.height + 2;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            graphics.setColor(Color.WHITE);
            graphics.drawGlyphVector(glyphs, 1 - bounds.x, 1 - bounds.y);
        } finally {
            graphics.dispose();
        }

        byte[] coverage = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        ByteBuffer pixels = MemoryUtil.memAlloc(coverage.length).put(coverage).flip();
        int alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        try {
            int texture = texture(GL11.GL_NEAREST, GL12.GL_CLAMP_TO_EDGE);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            boolean core = core();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, core ? GL30.GL_R8 : GL11.GL_ALPHA8, width, height, 0,
                    core ? GL11.GL_RED : GL11.GL_ALPHA, GL11.GL_UNSIGNED_BYTE, pixels);
            return new Strip(texture, width, height, bounds.x - 1, bounds.y - 1, advance);
        } finally {
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment);
            MemoryUtil.memFree(pixels);
        }
    }

    private static void free(Map<StripKey, Strip> strips) {
        for (Strip strip : strips.values()) {
            GL11.glDeleteTextures(strip.texture());
        }
        strips.clear();
    }

    @Override
    public void close() throws IOException {
        super.close();
        free(strips);
        free(drawn);
        for (int i = 0; i < programs.size(); i++) {
            GL20.glDeleteProgram(programs.get(i));
        }
        programs.clear();
        GL15.glDeleteBuffers(vertices);
        if (vertexArray != 0) {
            GL30.glDeleteVertexArrays(vertexArray);
        }
    }

    @Override
    void begin() {
        if (vertexArray != 0) {
            GL30.glBindVertexArray(vertexArray);
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vertices);
        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 4, GL11.GL_FLOAT, false, 0, 0);
        // Every color the shaders write is premultiplied
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    @Override
    void end() {
        GL20.glUseProgram(0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL20.glDisableVertexAttribArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        if (vertexArray != 0) {
            GL30.glBindVertexArray(0);
        }

        // Lines that left the screen free their strips
        free(strips);
        Map<StripKey, Strip> next = drawn;
        drawn = strips;
        strips = next;
    }

    @Override
    Effect effect(String name, String sampler, int texture) throws IOException {
        Program program = new Program(name, texture);
        GL20.glUseProgram(program.id);
        GL20.glUniform1i(GL20.glGetUniformLocation(program.id, sampler), 0);
        return program;
    }

    @Override
    Font createFont(Font data) {
        return data;
    }

    @Override
    void rect(float x, float y, float width, float height, float radius, int color) {
        if (color >>> 24 == 0) {
            return;
        }
        float scale = view.scale();
        float left = x * scale;
        float top = y * scale;
        float right = (x + width) * scale;
        float bottom = (y + height) * scale;
        rects.set("resolution", view.width(), view.height());
        rects.set("rect", left, top, right - left, bottom - top);
        rects.set("radius", SplashLayout.MINECRAFT_STYLE ? 0 : radius * scale);
        rects.color(color);
        quad(left - 1, top - 1, right + 1, bottom + 1);
    }

    /**
     * Measures a line that isn't drawn yet without rasterizing it, since wrapping tries many lengths of each line.
     */
    @Override
    float width(Font font, String text, float size) {
        StripKey key = key(font, text, size);
        Strip strip = drawn.get(key);
        if (strip == null) {
            strip = strips.get(key);
        }
        return (strip == null ? StripKey.advance(key.glyphs()) : strip.advance()) / view.scale();
    }

    @Override
    void text(Font font, String text, float x, float y, float size, int color) {
        StripKey key = key(font, text, size);
        Strip strip = drawn.get(key);
        if (strip == null) {
            strip = strips.remove(key);
            if (strip == null) {
                strip = raster(key);
            }
            drawn.put(key, strip);
        }
        if (strip.texture() == 0 || color >>> 24 == 0) {
            return;
        }
        int left = Math.round(x * view.scale()) + strip.left();
        int top = Math.round((y + BASELINE * size) * view.scale()) + strip.top();
        glyphs.color(color);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, strip.texture());
        quad(left, top, left + strip.width(), top + strip.height());
    }

    /**
     * Draws a quad in the viewport's pixels from its top left.
     */
    private void quad(float left, float top, float right, float bottom) {
        float x0 = left / view.width() * 2 - 1;
        float x1 = right / view.width() * 2 - 1;
        float y0 = 1 - top / view.height() * 2;
        float y1 = 1 - bottom / view.height() * 2;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Each corner's texture coordinates run from 0 at the top left
            FloatBuffer quad = stack.floats(x0, y0, 0, 0, x1, y0, 1, 0, x0, y1, 0, 1, x1, y1, 1, 1);
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, quad, GL15.GL_STREAM_DRAW);
        }
        GL11.glDrawArrays(GL11.GL_TRIANGLE_STRIP, 0, 4);
    }

    private StripKey key(Font font, String text, float size) {
        return new StripKey(text, size * view.scale() * (font == fallback ? fallbackScale : 1), font);
    }

    private record StripKey(String text, float pixels, Font font) {

        private static float advance(GlyphVector glyphs) {
            return (float) glyphs.getGlyphPosition(glyphs.getNumGlyphs()).getX();
        }

        private GlyphVector glyphs() {
            return font.deriveFont(pixels).createGlyphVector(TEXT, text);
        }

    }

    /**
     * A line of text as a texture, placed by its offset from the pen at the baseline.
     */
    private record Strip(int texture, int width, int height, int left, int top, float advance) { }

    private final class Program implements Effect {

        private final int id;
        private final int texture;

        private Program(String name, int texture) throws IOException {
            this.texture = texture;
            id = program(shader("screen.vert"), shader(name + ".frag"));
            programs.add(id);
        }

        @Override
        public void set(String uniform, float... values) {
            GL20.glUseProgram(id);
            int location = GL20.glGetUniformLocation(id, uniform);
            switch (values.length) {
                case 1 -> GL20.glUniform1fv(location, values);
                case 2 -> GL20.glUniform2fv(location, values);
                case 3 -> GL20.glUniform3fv(location, values);
                default -> GL20.glUniform4fv(location, values);
            }
        }

        @Override
        public void draw() {
            GL20.glUseProgram(id);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
            quad(0, 0, view.width(), view.height());
        }

        private void color(int color) {
            float alpha = (color >>> 24) / 255F;
            set("color", SplashPalette.red(color) * alpha, SplashPalette.green(color) * alpha,
                    SplashPalette.blue(color) * alpha, alpha);
        }

    }

}
