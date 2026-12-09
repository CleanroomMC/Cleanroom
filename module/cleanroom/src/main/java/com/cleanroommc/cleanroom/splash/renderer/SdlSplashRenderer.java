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
import com.cleanroommc.cleanroom.util.Sneaky;
import com.cleanroommc.kirino.engine.render.core.shader.ImmediateShaderAccess;
import com.cleanroommc.kirino.gl.GLResourceManager;
import com.cleanroommc.kirino.gl.buffer.view.VBOView;
import com.cleanroommc.kirino.gl.shader.Shader;
import com.cleanroommc.kirino.gl.shader.ShaderProgram;
import com.cleanroommc.kirino.gl.vao.VAO;
import com.cleanroommc.kirino.gl.vao.attribute.AttributeLayout;
import com.cleanroommc.kirino.gl.vao.attribute.Stride;
import com.cleanroommc.kirino.ui.simplegui.SimpleGuiRuntime;
import com.cleanroommc.kirino.ui.simpletext.ST_Config;
import com.cleanroommc.kirino.ui.simpletext.ST_FontBackendType;
import com.cleanroommc.kirino.ui.simpletext.SimpleTextRuntime;
import com.cleanroommc.kirino.ui.simpletext.atlas.Tex2DArrayGlyphAtlas;
import com.cleanroommc.kirino.ui.simpletext.backend.DefaultTextProducer;
import com.cleanroommc.kirino.ui.simpletext.backend.DefaultTextRenderer;
import com.cleanroommc.kirino.ui.simpletext.backend.FreeTypeFontHandle;
import com.cleanroommc.kirino.ui.simpletext.backend.freetype.FreeTypeManager;
import com.cleanroommc.kirino.utils.MinecraftResourceUtils;
import com.cleanroommc.kirino.utils.ResourceLocation;
import com.cleanroommc.mcttf.glyph.GlyphBuilder;

import com.google.common.base.Preconditions;
import com.google.common.io.Closer;
import org.apache.commons.io.IOUtils;
import org.jspecify.annotations.Nullable;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.freetype.FT_Face;
import org.lwjgl.util.freetype.FreeType;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * Draws the splash with Kirino on GL 4.6. The resource scope frees every GL object Kirino makes.
 */
public final class SdlSplashRenderer extends GlSplashRenderer<SimpleTextRuntime, byte[]> {

    private static final ResourceLocation FALLBACK_FONT = new ResourceLocation("kirino:fonts/jetbrains/jetbrains_mono_nl_regular.ttf");

    // Closes in reverse, so the scope comes last
    private final Closer closer = Closer.create();
    private final GLResourceManager.ResourceScope scope;
    private final ImmediateShaderAccess shaders;
    private final VAO dummyVao;
    private final SimpleGuiRuntime gui;
    private final FreeTypeManager freeType;

    // `gui` or the font that has begun, so neighbours of one kind share a draw call
    private @Nullable Object batch;

    public SdlSplashRenderer(Path gameDirectory, Path assetsDirectory, @Nullable String assetIndex) throws IOException {
        super(assetsDirectory, assetIndex, bytes -> bytes);
        CleanroomLog.splash().info("Splash Screen Backend: SDL + GL46");

        scope = GLResourceManager.openScope();
        closer.register(scope::close);
        try {
            shaders = ImmediateShaderAccess.fromSourceLoader(rl -> {
                try (InputStream input = MinecraftResourceUtils.getEarlyInputStream(rl)) {
                    return new String(input.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new IllegalStateException("Could not load splash shader " + rl, e);
                }
            });

            AttributeLayout layout = new AttributeLayout();
            layout.push(new Stride(0));
            dummyVao = new VAO(layout, null, (VBOView @Nullable []) null);

            gui = new SimpleGuiRuntime(shaders, dummyVao, SplashLayout.WIDTH, SplashLayout.HEIGHT);
            closer.register(gui::close);

            load(gameDirectory);

            freeType = FreeTypeManager.create();
            freeType.loggerName = "splash";
            freeType.init();
            closer.register(freeType::destroy);
            fallback = createText(freeType.load(FALLBACK_FONT, 0, 48), false);
            font = fallback;
        } catch (Throwable failure) {
            IOUtils.closeQuietlySuppress(this::close, failure);
            throw failure;
        }
    }

    @Override
    public void attach() {
        scope.share();
    }

    @Override
    public void detach() {
        scope.unshare();
    }

    @Override
    public void close() throws IOException {
        try (closer) {
            super.close();
        }
    }

    @Override
    @Nullable
    SimpleTextRuntime createFont(byte[] bytes) {
        ByteBuffer data = MemoryUtil.memAlloc(bytes.length).put(bytes).flip();
        closer.register(() -> {
            freeType.unload(data);
            MemoryUtil.memFree(data);
        });
        try {
            return createText(freeType.load(data, 0, 48), true);
        } catch (Throwable failure) {
            CleanroomLog.splash().warn("Could not initialize splash Minecraft text.", failure);
            return null;
        }
    }

    @Override
    Effect effect(String name, String sampler, int texture) {
        String vertex = name.equals("icon") ? name : "logo_animation";
        Shader vertexShader = shaders.makeShader(new ResourceLocation("cleanroom:shaders/" + vertex + ".vert"));
        Shader fragmentShader = shaders.makeShader(new ResourceLocation("cleanroom:shaders/" + name + ".frag"));
        shaders.submitToGL(vertexShader, fragmentShader);
        ShaderProgram program = shaders.makeProgram(true, vertexShader, fragmentShader);
        program.uniform1i(sampler, 0);
        return new Fullscreen(program, texture);
    }

    /**
     * Draws the glyphs invisibly and waits, so the frames that show them don't stall on the atlas.
     */
    @Override
    void warmUp(SimpleTextRuntime font, String text) {
        text(font, text, 0, 0, 40, 0x00FFFFFF);
        flush();
        GL11.glFinish();
    }

    @Override
    float width(SimpleTextRuntime font, String text, float size) {
        return text.isEmpty() ? 0 : font.simulate(text, 0, 0, size).getLineWidth();
    }

    @Override
    void text(SimpleTextRuntime font, String text, float x, float y, float size, int color) {
        if (batch != font) {
            flush();
            font.begin();
            batch = font;
        }
        font.append(text, x, y, size, color);
    }

    @Override
    void rect(float x, float y, float width, float height, float radius, int color) {
        if (batch != gui) {
            flush();
            gui.begin();
            batch = gui;
        }
        gui.append(stream -> stream.rectEx(x, y, width, height, color)
                .radius(SplashLayout.MINECRAFT_STYLE ? 0 : radius, 1)
                .emit());
    }

    @Override
    void flush() {
        Object batch = this.batch;
        this.batch = null;
        if (batch == gui) {
            gui.endDraw();
        } else if (batch != null) {
            ((SimpleTextRuntime) batch).endDraw();
        }
    }

    private SimpleTextRuntime createText(FT_Face face, boolean minecraftFont) {
        ST_Config config = new ST_Config(ST_FontBackendType.FREE_TYPE, 48, 16, 12,
                FreeType.FT_LOAD_RENDER | FreeType.FT_LOAD_NO_HINTING);
        SimpleTextRuntime text = new SimpleTextRuntime(_ -> new FreeTypeFontHandle(face),
                runtime -> {
                    DefaultTextRenderer renderer = new DefaultTextRenderer(runtime, new Tex2DArrayGlyphAtlas(1024,
                                    1024),
                            shaders, 256, SplashLayout.WIDTH, SplashLayout.HEIGHT);
                    renderer.loggerName = "splash";
                    return renderer;
                },
                runtime -> {
                    int layoutPixelSize = config.pixelSize();
                    if (!minecraftFont) {
                        int capHeight = runtime.getGlyphMetrics(runtime.getFont().getGlyphIndex('A')).getGlyphHeight();
                        layoutPixelSize = Math.round(capHeight * GlyphBuilder.LINE_HEIGHT_PIXELS
                                        / (float) GlyphBuilder.MC_LINE_TOP_PIXELS);
                    }
                    return new DefaultTextProducer(runtime, layoutPixelSize, GlyphBuilder.LINE_HEIGHT_PIXELS);
                },
                shaders, new SimpleGuiRuntime(shaders, dummyVao, SplashLayout.WIDTH, SplashLayout.HEIGHT),
                new SimpleGuiRuntime(shaders, dummyVao, SplashLayout.WIDTH, SplashLayout.HEIGHT), config);
        closer.register(() -> Sneaky.run(text::close));
        return text;
    }

    private final class Fullscreen implements Effect {

        private final ShaderProgram program;
        private final int texture;

        private Fullscreen(ShaderProgram program, int texture) {
            this.program = program;
            this.texture = texture;
        }

        @Override
        public void set(String uniform, float... values) {
            Preconditions.checkState(program.uniformLocation(uniform) >= 0, "Missing uniform: %s", uniform);
            switch (values.length) {
                case 1 -> program.uniform1f(uniform, values[0]);
                case 2 -> program.uniform2f(uniform, values[0], values[1]);
                default -> program.uniform3f(uniform, values[0], values[1], values[2]);
            }
        }

        @Override
        public void draw() {
            GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL45.glBindTextureUnit(0, texture);
            dummyVao.bind();
            program.use();
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
            program.use0();
            VAO.bind(0);
            GL45.glBindTextureUnit(0, 0);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        }

    }

}
