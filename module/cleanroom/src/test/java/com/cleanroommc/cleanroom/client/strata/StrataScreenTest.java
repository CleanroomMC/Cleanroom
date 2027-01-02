/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.strata;

import com.cleanroommc.cleanroom.client.strata.LayerBand.Kind;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.strata.source.PackOrder;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.lwjgly.LWJGLY;
import com.cleanroommc.lwjgly.spi.WindowBridge;
import com.cleanroommc.test.HiddenWindow;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.collect.HashBiMap;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderItem;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.I18n;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.LanguageManager;
import net.minecraft.client.resources.Locale;
import net.minecraft.client.resources.ResourcePackRepository;
import net.minecraft.client.resources.SimpleResource;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.ItemStack;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.client.FMLClientHandler;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;
import net.minecraftforge.fml.relauncher.Side;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;
import static org.lwjgl.sdl.SDLHints.SDL_HINT_VIDEO_DRIVER;
import static org.lwjgl.sdl.SDLHints.SDL_SetHint;

/**
 * Runs the real screen through {@link Minecraft#displayGuiScreen} on a GL context without a visible window. Skipped
 * where none can be made.
 */
// Swaps the game instance and GL state caches
@ForgeTestRunner.Isolated
class StrataScreenTest {

    private static final ImagineBreaker BREAKER = Index.get();
    private static final int WIDTH = 640;
    private static final int HEIGHT = 360;
    private static final ResourceLocation BACKGROUND = new ResourceLocation("test", "background");

    @TempDir static Path home;

    private static Game game;
    private static boolean buttonDown;

    private StrataScreen screen;

    @BeforeAll
    static void createGame() throws IOException {
        SDL_SetHint(SDL_HINT_VIDEO_DRIVER, "offscreen");
        HiddenWindow.open(WIDTH, HEIGHT);
        installInput();

        Launch.minecraftHome = home.toFile();
        BREAKER.set(null, BREAKER.declaredField(CleanroomEnvironment.class, "side"), Side.CLIENT);
        Bootstrap.register();
        new ForgeLifecycle(null, _ -> { });
        BREAKER.ensureInitialized(ModLoading.class);
        BREAKER.set(null, BREAKER.declaredField(ModLoading.class, "mods"), List.of(mod("examplemod"), mod("othermod")));

        BREAKER.set(FMLClientHandler.instance(), BREAKER.declaredField(FMLClientHandler.class, "guiFactories"),
                HashBiMap.create());

        game = BREAKER.allocate(Game.class);
        BREAKER.set(null, BREAKER.declaredField(Minecraft.class, "instance"), game);
        BREAKER.set(null, BREAKER.declaredField(I18n.class, "i18nLocale"), new Locale());
        GameSettings settings = new GameSettings() {

            @Override
            public void saveOptions() { }

        };
        game.gameSettings = settings;
        game.displayWidth = WIDTH;
        game.displayHeight = HEIGHT;
        set("thread", Thread.currentThread());
        set("languageManager", BREAKER.allocate(LanguageManager.class));
        set("soundHandler", BREAKER.allocate(Silence.class));
        set("renderItem", BREAKER.allocate(NoItems.class));
        OpenGlHelper.initializeTextures();
        Resources resources = new Resources();
        set("resourceManager", resources);
        game.renderEngine = new TextureManager(resources);
        game.fontRenderer = new FontRenderer(settings, new ResourceLocation("textures/font/ascii.png"),
                game.renderEngine, false);
        game.fontRenderer.onResourceManagerReload(resources);
        set("resourcePackRepository", new ResourcePackRepository(home.resolve("resourcepacks").toFile(),
                        home.resolve("server-resource-packs").toFile(), new DefaultPack(), new MetadataSerializer(),
                        settings));

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glOrtho(0, WIDTH, HEIGHT, 0, 1000, 3000);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glTranslatef(0, 0, -2000);
    }

    @AfterAll
    static void destroyGame() {
        LWJGLY.setWindowBridge(null);
        HiddenWindow.close();
    }

    private static void installInput() {
        LWJGLY.setWindowBridge((WindowBridge) Proxy.newProxyInstance(WindowBridge.class.getClassLoader(),
                        new Class<?>[] { WindowBridge.class }, (_, method, _) -> switch (method.getName()) {
                            case "mouseButtonDown" -> buttonDown;
                            case "focused" -> true;
                            case "width" -> WIDTH;
                            case "height" -> HEIGHT;
                            case "nextMouseEvent", "nextKeyEvent", "grabMouse", "textInput", "mousePosition" -> null;
                            case "mouseX", "mouseY", "takeMouseDeltaX", "takeMouseDeltaY", "takeMouseWheel" -> 0.0F;
                            case "mouseGrabbed", "mouseInside", "keyDown" -> false;
                            default -> throw new AssertionError(method);
                        }));
    }

    private static ModContainer mod(String id) {
        ModMetadata metadata = new ModMetadata();
        metadata.modId = id;
        metadata.name = id;
        metadata.version = "1.0";
        return new DummyModContainer(metadata);
    }

    private static void set(String field, Object value) {
        BREAKER.set(game, BREAKER.declaredField(Minecraft.class, field), value);
    }

    private static void writePack(String name) throws IOException {
        Path dir = Files.createDirectories(home.resolve("strata").resolve(name));
        Files.writeString(dir.resolve("stratum.json"),
                "{\"id\": \"" + name + "\", \"version\": \"2.0\", \"name\": \"Pack " + name + "\"}");
        Files.write(dir.resolve("pack.png"), image());
    }

    private static byte[] image() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    private static Set<Namespaced> packTextures() {
        Map<Namespaced, ?> textures = (Map<Namespaced, ?>) BREAKER.get(game.renderEngine, BREAKER.declaredField(
                        TextureManager.class, "mapTextureObjects"));
        return Set.copyOf(textures.keySet()
                        .stream()
                        .filter(location -> location.path().contains("cleanroom_strata_pack"))
                        .toList());
    }

    private static void showBackground() {
        game.renderEngine.loadTexture(BACKGROUND, new DynamicTexture(1, 1));
        BREAKER.set(null, BREAKER.declaredField(ModCatalog.class, "cachedBackground"), new ImageInfo(BACKGROUND, 1, 1));
    }

    private static void press(String key) {
        String label = I18n.format(key);
        GuiScreen current = game.currentScreen;
        List<GuiButton> buttons = (List<GuiButton>) BREAKER.get(current, BREAKER.declaredField(GuiScreen.class,
                        "buttonList"));
        GuiButton button = buttons.stream().filter(b -> b.displayString.equals(label)).findFirst().orElseThrow();
        ((StrataButton) button).onClick();
    }

    @BeforeEach
    void openScreen() throws IOException {
        buttonDown = false;
        game.reloads = 0;
        game.world = null;
        for (String dir : List.of("strata", "resourcepacks")) {
            FileUtils.deleteDirectory(home.resolve(dir).toFile());
            Files.createDirectories(home.resolve(dir));
        }
        writePack("alpha");
        writePack("beta");
        this.screen = new StrataScreen(new Other(), StrataScreen.Tab.STRATA);
        game.displayGuiScreen(this.screen);
        this.draw();
    }

    @AfterEach
    void closeScreen() {
        game.displayGuiScreen(new Other());
        assertThat(packTextures()).isEmpty();
    }

    @Test
    void anotherScreenTakingOverFreesTheTextures() {
        assertThat(packTextures()).hasSizeGreaterThanOrEqualTo(2);
        showBackground();

        // A mod or a disconnect replaces the screen without asking it
        game.displayGuiScreen(new Other());

        assertThat(packTextures()).isEmpty();
        assertThat(game.renderEngine.getTexture(BACKGROUND)).isNull();
        assertThat(ModCatalog.currentBackground()).isSameAs(ModCatalog.MISSING_BACKGROUND_INFO);

        // And coming back uploads them again
        game.displayGuiScreen(this.screen);
        this.draw();
        assertThat(packTextures()).hasSizeGreaterThanOrEqualTo(2);
        game.displayGuiScreen(new Other());
        assertThat(packTextures()).isEmpty();
        assertThat(game.renderEngine.getTexture(BACKGROUND)).isNull();
    }

    @Test
    void escapeWithEditsAsksFirst() throws IOException {
        assertThat(this.enabled()).containsExactly("strata/beta", "strata/alpha");
        this.screen.layers().select(this.pack("alpha"));
        this.screen.layers().toggleSelected();
        assertThat(this.enabled()).containsExactly("strata/beta");

        this.press(Keyboard.KEY_ESCAPE);
        assertThat(game.currentScreen).isInstanceOf(StrataUnsavedPrompt.class);
        this.draw();
        press("gui.cancel");
        assertThat(game.currentScreen).isSameAs(this.screen);
        assertThat(this.enabled()).containsExactly("strata/beta");

        this.press(Keyboard.KEY_ESCAPE);
        press("cleanroom.strata.unsaved.discard");
        assertThat(game.currentScreen).isInstanceOf(Other.class);
        assertThat(PackOrder.read(home.resolve("strata")).isEmpty()).isTrue();
        assertThat(game.reloads).isZero();
    }

    @Test
    void savingFromThePromptWritesAndReloads() throws IOException {
        this.screen.layers().select(this.pack("alpha"));
        this.screen.layers().toggleSelected();
        this.press(Keyboard.KEY_ESCAPE);
        press("cleanroom.strata.unsaved.save");

        assertThat(game.currentScreen).isInstanceOf(Other.class);
        assertThat(PackOrder.read(home.resolve("strata")).disabled()).containsExactly("strata/alpha");
        assertThat(game.reloads).isEqualTo(1);
    }

    @Test
    void anOrderThatCannotBeWrittenKeepsTheEdits() throws IOException {
        this.screen.layers().select(this.pack("alpha"));
        this.screen.layers().toggleSelected();
        // Another program breaks the file while the screen is open
        Files.writeString(home.resolve("strata/order.json"), "{ broken");
        this.press(Keyboard.KEY_ESCAPE);
        press("cleanroom.strata.unsaved.save");

        assertThat(game.currentScreen).isSameAs(this.screen);
        assertThat(this.screen.layers().changedBands()).isEqualTo(1);
        assertThat(game.reloads).isZero();
        assertThat(home.resolve("strata/order.json")).hasContent("{ broken");
        this.draw();
    }

    private void draw() {
        game.currentScreen.drawScreen(-100, -100, 0.0F);
        assertThat(GL11.glGetError()).isZero();
    }

    private LayerBand band(Kind kind) {
        return this.screen.layers().bands().stream().filter(band -> band.kind == kind).findFirst().orElseThrow();
    }

    private LayerRow pack(String name) {
        LayerBand band = this.band(Kind.STRATA_PACKS);
        return band.find(new LayerRow(band, "strata/" + name, name, Set.of()));
    }

    private List<String> enabled() {
        return this.band(Kind.STRATA_PACKS).enabled.stream().map(row -> row.name).toList();
    }

    private void press(int key) throws IOException {
        ((StrataScreen) game.currentScreen).keyTyped('\0', key);
    }

    private static final class Other extends GuiScreen { }

    private static final class Game extends Minecraft {

        int reloads;

        private Game() {
            super(null);
        }

        @Override
        public void refreshResources() {
            this.reloads++;
        }

    }

    private static final class Silence extends SoundHandler {

        private Silence() {
            super(null, null);
        }

        @Override
        public void playSound(ISound sound) { }

    }

    private static final class NoItems extends RenderItem {

        private NoItems() {
            super(null, null, null);
        }

        @Override
        public void renderItemAndEffectIntoGUI(ItemStack stack, int x, int y) { }

    }

    /**
     * The game's assets, with a blank image for any that isn't on the classpath.
     */
    private static final class Resources implements IReloadableResourceManager {

        @Override
        public void reloadResources(List<IResourcePack> packs) { }

        @Override
        public void registerReloadListener(IResourceManagerReloadListener listener) { }

        @Override
        public Set<String> getResourceDomains() {
            return Set.of("minecraft");
        }

        @Override
        public IResource getResource(ResourceLocation location) throws IOException {
            InputStream in = Minecraft.class.getResourceAsStream("/assets/" + location.getNamespace() + "/"
                            + location.getPath());
            return new SimpleResource("test", location, in == null ? new ByteArrayInputStream(image()) : in, null,
                    new MetadataSerializer());
        }

        @Override
        public List<IResource> getAllResources(ResourceLocation location) throws IOException {
            return List.of(this.getResource(location));
        }

    }

    private static final class DefaultPack implements IResourcePack {

        @Override
        public InputStream getInputStream(ResourceLocation location) throws IOException {
            throw new FileNotFoundException(location.toString());
        }

        @Override
        public boolean resourceExists(ResourceLocation location) {
            return false;
        }

        @Override
        public Set<String> getResourceDomains() {
            return Set.of();
        }

        @Override
        public <T extends IMetadataSection> T getPackMetadata(MetadataSerializer serializer, String section) {
            return null;
        }

        @Override
        public BufferedImage getPackImage() {
            return new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        }

        @Override
        public String getPackName() {
            return "Default";
        }

    }

}
