/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client;

import com.cleanroommc.cleanroom.strata.client.AtlasUpload;
import com.cleanroommc.test.HiddenWindow;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.FallbackResourceManager;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.LanguageManager;
import net.minecraft.client.resources.Locale;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.ProgressManager;
import net.minecraftforge.fml.common.ProgressManager.ProgressBar;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.sdl.SDLHints.SDL_HINT_VIDEO_DRIVER;
import static org.lwjgl.sdl.SDLHints.SDL_SetHint;

/**
 * Draws the overlay in the middle of other GL work, in a real context without a visible window. Skipped where none can
 * be made.
 */
// Swaps the game instance and GL state caches
@ForgeTestRunner.Isolated
public class ReloadOverlaySafetyTest {

    private static final int WIDTH = 640;
    private static final int HEIGHT = 480;
    private static final int[] TOGGLES = {
            GL11.GL_BLEND, GL11.GL_ALPHA_TEST, GL11.GL_DEPTH_TEST, GL11.GL_LIGHTING, GL11.GL_FOG, GL11.GL_CULL_FACE,
            GL11.GL_COLOR_MATERIAL
    };

    private static Game game;

    private ProgressBar bar;

    @BeforeAll
    static void createContext() {
        SDL_SetHint(SDL_HINT_VIDEO_DRIVER, "offscreen");
        HiddenWindow.open(WIDTH, HEIGHT);

        ImagineBreaker breaker = Index.get();
        game = breaker.allocate(Game.class);
        GameSettings settings = breaker.allocate(GameSettings.class);
        settings.fboEnable = true;
        set("gameSettings", settings);
        set("thread", Thread.currentThread());
        set("languageManager", breaker.allocate(LanguageManager.class));
        EntityRenderer renderer = breaker.allocate(EntityRenderer.class);
        breaker.set(renderer, breaker.declaredField(EntityRenderer.class, "mc"), game);
        set("entityRenderer", renderer);
        set("fontRenderer", breaker.allocate(Font.class));
        game.displayWidth = WIDTH;
        game.displayHeight = HEIGHT;
        breaker.set(null, breaker.declaredField(Minecraft.class, "instance"), game);
        breaker.set(null, breaker.declaredField(I18n.class, "i18nLocale"), new Locale());
        OpenGlHelper.initializeTextures();
        assumeTrue(OpenGlHelper.isFramebufferEnabled(), "no framebuffer objects");
    }

    @AfterAll
    static void destroyContext() {
        HiddenWindow.close();
    }

    private static void set(String field, Object value) {
        ImagineBreaker breaker = Index.get();
        breaker.set(game, breaker.declaredField(Minecraft.class, field), value);
    }

    private static IntBuffer ints(int name) {
        IntBuffer out = BufferUtils.createIntBuffer(16);
        GlStateManager.glGetInteger(name, out);
        return out;
    }

    private static List<Float> floats(int name) {
        FloatBuffer out = BufferUtils.createFloatBuffer(16);
        GlStateManager.getFloat(name, out);
        List<Float> list = new ArrayList<>();
        while (out.hasRemaining()) {
            list.add(out.get());
        }
        return list;
    }

    /**
     * What GL itself holds, past every cache.
     */
    private static Map<String, Object> state() {
        Map<String, Object> state = new LinkedHashMap<>();
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        state.put("active texture", active);
        for (int unit = 0; unit < 2; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            state.put("texture " + unit, GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D));
            state.put("texture enabled " + unit, GL11.glIsEnabled(GL11.GL_TEXTURE_2D));
        }
        GL13.glActiveTexture(active);
        state.put("framebuffer", GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING));
        state.put("viewport", ints(GL11.GL_VIEWPORT).slice(0, 4));
        state.put("matrix mode", GL11.glGetInteger(GL11.GL_MATRIX_MODE));
        state.put("projection", floats(GL11.GL_PROJECTION_MATRIX));
        state.put("modelview", floats(GL11.GL_MODELVIEW_MATRIX));
        state.put("projection depth", GL11.glGetInteger(GL11.GL_PROJECTION_STACK_DEPTH));
        state.put("modelview depth", GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH));
        for (int toggle : TOGGLES) {
            state.put("enabled " + toggle, GL11.glIsEnabled(toggle));
        }
        state.put("blend", List.of(GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), GL11.glGetInteger(GL14.GL_BLEND_DST_RGB),
                        GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA)));
        state.put("alpha func", GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC));
        state.put("alpha ref", GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF));
        state.put("depth mask", GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK));
        state.put("color mask", ints(GL11.GL_COLOR_WRITEMASK).slice(0, 4));
        state.put("color", floats(GL11.GL_CURRENT_COLOR).subList(0, 4));
        return state;
    }

    private static int texture() {
        int texture = GL11.glGenTextures();
        GlStateManager.bindTexture(texture);
        TextureUtil.allocateTextureImpl(texture, 0, 16, 16);
        return texture;
    }

    /**
     * Sets state no frame leaves behind.
     */
    private static void work(boolean on) {
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        GlStateManager.bindTexture(texture());
        toggle(on, GlStateManager::enableTexture2D, GlStateManager::disableTexture2D);
        GlStateManager.setActiveTexture(OpenGlHelper.lightmapTexUnit);
        GlStateManager.bindTexture(texture());
        toggle(on, GlStateManager::enableTexture2D, GlStateManager::disableTexture2D);
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.loadIdentity();
        GlStateManager.ortho(0, 3, 0, 5, -7, 7);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.loadIdentity();
        GlStateManager.translate(1F, 2F, 3F);
        GlStateManager.matrixMode(on ? GL11.GL_TEXTURE : GL11.GL_PROJECTION);
        GlStateManager.viewport(3, 5, 77, 99);
        toggle(on, GlStateManager::enableBlend, GlStateManager::disableBlend);
        toggle(on, GlStateManager::enableAlpha, GlStateManager::disableAlpha);
        toggle(on, GlStateManager::enableDepth, GlStateManager::disableDepth);
        toggle(on, GlStateManager::enableLighting, GlStateManager::disableLighting);
        toggle(on, GlStateManager::enableFog, GlStateManager::disableFog);
        toggle(on, GlStateManager::enableCull, GlStateManager::disableCull);
        toggle(on, GlStateManager::enableColorMaterial, GlStateManager::disableColorMaterial);
        GlStateManager.tryBlendFuncSeparate(GL11.GL_DST_COLOR, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_SRC_ALPHA);
        GlStateManager.alphaFunc(GL11.GL_LEQUAL, 0.25F);
        GlStateManager.depthMask(on);
        GlStateManager.colorMask(on, true, false, true);
        GlStateManager.color(0.25F, 0.5F, 0.75F, 0.5F);
    }

    private static void toggle(boolean on, Runnable enable, Runnable disable) {
        (on ? enable : disable).run();
    }

    /**
     * Pumps until a frame drew, since the overlay waits out short work and fades in.
     */
    private static void pumpUntilDrawn() throws InterruptedException {
        int frames = game.frames;
        for (int i = 0; i < 200 && game.frames == frames; i++) {
            ReloadOverlay.pump();
            Thread.sleep(5);
        }
        assertThat(game.frames).as("frames drawn").isGreaterThan(frames);
    }

    @BeforeEach
    void setUp() {
        assertThat(GL11.glGetError()).as("GL error").isEqualTo(GL11.GL_NO_ERROR);
        set("renderEngine", new TextureManager(new FallbackResourceManager(new MetadataSerializer())));
        set("framebuffer", new Framebuffer(WIDTH, HEIGHT, true));
        game.onDisplay = null;
        bar = ProgressManager.push("Reloading", 2);
        bar.step("first");
    }

    @AfterEach
    void tearDown() {
        ProgressManager.setListener(null);
        bar.step("last");
        ProgressManager.pop(bar);
        assertThat(GL11.glGetError()).as("GL error").isEqualTo(GL11.GL_NO_ERROR);
    }

    @ParameterizedTest
    @ValueSource(booleans = { true, false })
    void aFrameInTheMiddleOfAnUploadLeavesGlAsItWas(boolean on) throws Exception {
        Framebuffer other = new Framebuffer(128, 128, false);
        work(on);
        other.bindFramebuffer(false);
        Map<String, Object> before = state();

        // The frame's own text and window update report progress again
        game.onDisplay = ReloadOverlay::pump;
        pumpUntilDrawn();

        assertThat(state()).isEqualTo(before);
        assertThat(game.nested).as("frames drawn inside a frame").isZero();
    }

    @Test
    void theStateCacheAgreesWithGlAfterwards() throws Exception {
        work(true);
        // Changes GL behind the cache, as a mod calling GL11 does
        GL11.glDisable(GL11.GL_BLEND);
        pumpUntilDrawn();
        assertThat(GL11.glIsEnabled(GL11.GL_BLEND)).isFalse();
        GlStateManager.enableBlend();
        assertThat(GL11.glIsEnabled(GL11.GL_BLEND)).isTrue();

        int texture = texture();
        GlStateManager.bindTexture(0);
        pumpUntilDrawn();
        GlStateManager.bindTexture(texture);
        assertThat(GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D)).isEqualTo(texture);
    }

    @Test
    void texturesBoundForTheFirstTimeDuringAReloadJoinTheNextOne() throws Exception {
        TextureManager textures = game.getTextureManager();
        List<String> loads = new ArrayList<>();
        List<ResourceLocation> reloading = new ArrayList<>();
        ResourceLocation deleted = new ResourceLocation("mod", "deleted");
        for (int i = 0; i < 64; i++) {
            ResourceLocation location = new ResourceLocation("mod", "t" + i);
            reloading.add(location);
            textures.loadTexture(location,
                    new ModTexture(() -> {
                        loads.add(location.getPath());
                        if (loads.size() <= 64) {
                            return;
                        }
                        // As a mod's texture that is made from another one
                        textures.bindTexture(new ResourceLocation("mod", "uncached_" + location.getPath()));
                        textures.deleteTexture(deleted);
                        ReloadOverlay.pump();
                    }));
        }
        textures.loadTexture(deleted, new ModTexture(() -> { }));
        ProgressManager.setListener(new Listener(() -> {
            textures.bindTexture(new ResourceLocation("mod", "from_listener_" + loads.size()));
            ReloadOverlay.pump();
        }));
        Thread.sleep(200);
        int frames = game.frames;

        loads.clear();
        loads.addAll(Collections.nCopies(64, ""));
        textures.onResourceManagerReload(null);
        assertThat(game.frames).as("frames drawn while textures reload").isGreaterThan(frames);

        ProgressManager.setListener(null);
        assertThat(loads.subList(64, loads.size())).containsExactlyInAnyOrderElementsOf(reloading.stream()
                        .map(ResourceLocation::getPath)
                        .toList());
        for (ResourceLocation location : reloading) {
            assertThat(textures.getTexture(location)).isInstanceOf(ModTexture.class);
            assertThat(textures.getTexture(new ResourceLocation("mod", "uncached_" + location.getPath()))).isNotNull();
        }
        assertThat(textures.getTexture(deleted)).as("a texture deleted during the reload").isNull();
        assertThat(textures.getTexture(Gui.OPTIONS_BACKGROUND)).as("the overlay's background").isNull();
    }

    @Test
    void uploadIgnoresUnpackStateAndKeepsCustomSpritesOnThisThread() {
        List<TextureAtlasSprite> sprites = new ArrayList<>();
        List<Thread> threads = Collections.synchronizedList(new ArrayList<>());
        Random random = new Random(3);
        for (int i = 0; i < 40; i++) {
            TextureAtlasSprite sprite = i % 4 == 0
                    ? new ModSprite("mod:s" + i, threads)
                    : new TextureMap("textures").registerSprite(new ResourceLocation("mod:s" + i));
            sprite.setIconWidth(16);
            sprite.setIconHeight(16);
            int[][] levels = { new int[256], new int[64] };
            for (int[] level : levels) {
                Arrays.setAll(level, _ -> random.nextInt());
            }
            sprite.setFramesTextureData(new ArrayList<>(List.<int[][]>of(levels)));
            sprites.add(sprite);
        }
        Stitcher stitcher = new Stitcher(1024, 1024, 0, 1);
        sprites.forEach(stitcher::addSprite);
        stitcher.doStitch();
        List<TextureAtlasSprite> slots = stitcher.getStichSlots();
        int width = stitcher.getCurrentWidth();
        int height = stitcher.getCurrentHeight();
        int atlas = GL11.glGenTextures();
        TextureUtil.allocateTextureImpl(atlas, 1, width, height);
        GlStateManager.bindTexture(atlas);
        int[] names = {
                GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS,
                GL11.GL_UNPACK_SKIP_PIXELS
        };
        int[] values = { 8, 7, 3, 2 };
        for (int i = 0; i < names.length; i++) {
            GL11.glPixelStorei(names[i], values[i]);
        }
        try {
            assertThat(AtlasUpload.upload(slots, width, height, 1)).hasSize(sprites.size());
            for (int i = 0; i < names.length; i++) {
                assertThat(GL11.glGetInteger(names[i])).isEqualTo(values[i]);
            }
        } finally {
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
            for (int i = 1; i < names.length; i++) {
                GL11.glPixelStorei(names[i], 0);
            }
        }
        for (int level = 0; level < 2; level++) {
            int[] pixels = new int[(width >> level) * (height >> level)];
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, level, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
            for (TextureAtlasSprite sprite : sprites) {
                int side = 16 >> level;
                int[] uploaded = new int[side * side];
                for (int row = 0; row < side; row++) {
                    int from = ((sprite.getOriginY() >> level) + row) * (width >> level)
                            + (sprite.getOriginX() >> level);
                    System.arraycopy(pixels, from, uploaded, row * side, side);
                }
                assertThat(uploaded).as(sprite.getIconName()).isEqualTo(sprite.getFrameTextureData(0)[level]);
            }
        }
        assertThat(threads).isNotEmpty().containsOnly(Thread.currentThread());
    }

    /**
     * Counts the frames shown in place of a window.
     */
    private static final class Game extends Minecraft {

        int frames;
        int nested;
        boolean showing;
        Runnable onDisplay;

        private Game() {
            super(null);
        }

        @Override
        public void updateDisplay() {
            if (showing) {
                nested++;
                return;
            }
            showing = true;
            frames++;
            if (onDisplay != null) {
                onDisplay.run();
            }
            showing = false;
        }

    }

    /**
     * Binds a texture as text does, and pumps as its glyph loads could.
     */
    private static final class Font extends FontRenderer {

        private Font() {
            super(null, null, null, false);
        }

        @Override
        public int drawStringWithShadow(String text, float x, float y, int color) {
            GlStateManager.enableAlpha();
            GlStateManager.bindTexture(texture());
            ReloadOverlay.pump();
            return 0;
        }

        @Override
        public int getStringWidth(String text) {
            return text.length();
        }

        @Override
        public String trimStringToWidth(String text, int width) {
            return text;
        }

    }

    private static final class ModTexture extends AbstractTexture {

        private final Runnable load;

        ModTexture(Runnable load) {
            this.load = load;
        }

        @Override
        public void loadTexture(IResourceManager manager) {
            load.run();
        }

    }

    /**
     * Records which thread asks for its frames, which a mod's sprite may build then.
     */
    private static final class ModSprite extends TextureAtlasSprite {

        private final List<Thread> threads;

        ModSprite(String name, List<Thread> threads) {
            super(name);
            this.threads = threads;
        }

        @Override
        public int[][] getFrameTextureData(int index) {
            threads.add(Thread.currentThread());
            return super.getFrameTextureData(index);
        }

    }

    private record Listener(Runnable step) implements ProgressManager.Listener {

        @Override
        public void onPush(ProgressBar bar) {
            step.run();
        }

        @Override
        public void onStep(ProgressBar bar) {
            step.run();
        }

        @Override
        public void onPop(ProgressBar bar) {
            step.run();
        }

    }

}
