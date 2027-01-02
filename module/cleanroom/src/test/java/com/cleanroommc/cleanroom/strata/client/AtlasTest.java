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

import com.cleanroommc.test.HiddenWindow;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.PngSizeInfo;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.FolderResourcePack;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.data.AnimationMetadataSection;
import net.minecraft.client.resources.data.AnimationMetadataSectionSerializer;
import net.minecraft.client.resources.data.MetadataSerializer;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AtlasTest {

    private static final int LEVELS = 4;

    private final TextureMap map = new TextureMap("textures");
    private final MetadataSerializer serializer = new MetadataSerializer();
    private final Random random = new Random(7);

    @TempDir Path dir;

    private StrataResourceManager manager;

    /**
     * {@code TextureUtil}'s static init makes a GL texture, which the game does on the client thread long before any
     * atlas loads. A hidden window gives this thread a context for it.
     */
    @BeforeAll
    static void context() {
        HiddenWindow.open(1, 1);
        // Its upload reads the game settings
        ImagineBreaker breaker = Index.get();
        Minecraft minecraft = breaker.allocate(Minecraft.class);
        breaker.set(minecraft, breaker.declaredField(Minecraft.class, "gameSettings"),
                breaker.allocate(GameSettings.class));
        breaker.set(null, breaker.declaredField(Minecraft.class, "instance"), minecraft);
        assertThat(TextureUtil.MISSING_TEXTURE_DATA).isNotEmpty();
    }

    @AfterAll
    static void destroy() {
        Index.get().set(null, Index.get().declaredField(Minecraft.class, "instance"), null);
        HiddenWindow.close();
    }

    private static int[][][] frames(TextureAtlasSprite sprite) {
        return IntStream.range(0, sprite.getFrameCount()).mapToObj(sprite::getFrameTextureData).toArray(int[][][]::new);
    }

    private static AtlasPacker.Packed pack(List<Stitcher.Holder> holders) {
        AtlasPacker.Packed packed = AtlasPacker.pack(holders, 16384, 16384);
        int step = 1 << LEVELS;
        assertThat(packed.sprites()).hasSize(holders.size());
        assertThat(List.of(packed.width(), packed.height())).allMatch(side -> Integer.bitCount(side) == 1);
        boolean[] taken = new boolean[packed.width() / step * (packed.height() / step)];
        for (Stitcher.Holder holder : holders) {
            TextureAtlasSprite sprite = holder.getAtlasSprite();
            int left = sprite.getOriginX();
            int top = sprite.getOriginY();
            assertThat(List.of(left % step, top % step)).containsOnly(0);
            assertThat(left + holder.getWidth()).isLessThanOrEqualTo(packed.width());
            assertThat(top + holder.getHeight()).isLessThanOrEqualTo(packed.height());
            assertThat(sprite.getMinU()).isEqualTo((float) left / packed.width());
            for (int y = top / step; y < (top + holder.getHeight()) / step; y++) {
                for (int x = left / step; x < (left + holder.getWidth()) / step; x++) {
                    int cell = y * (packed.width() / step) + x;
                    assertThat(taken[cell]).as("%s overlaps", sprite.getIconName()).isFalse();
                    taken[cell] = true;
                }
            }
        }
        return packed;
    }

    @BeforeEach
    void start() {
        System.setProperty("cleanroom.threads", "4");
        serializer.registerMetadataSectionType(new AnimationMetadataSectionSerializer(),
                AnimationMetadataSection.class);
        manager = new StrataResourceManager(Map.of(), serializer);
        map.setMipmapLevels(LEVELS);
    }

    @AfterEach
    void end() {
        System.clearProperty("cleanroom.threads");
        serve(null);
    }

    @RepeatedTest(5)
    void workersLoadEachSpriteAsVanillaDoes() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        List<String> names = new ArrayList<>(List.of("animated", "tall", "missing"));
        for (int i = 0; i < 60; i++) {
            int side = i % 3 == 0 ? 32 : 16;
            files.put("s" + i + ".png", png(side, side));
            names.add("s" + i);
        }
        files.put("animated.png", png(16, 48));
        files.put("animated.png.mcmeta", "{\"animation\":{\"frametime\":2}}".getBytes(UTF_8));
        files.put("tall.png", png(16, 32));
        pack(files);
        Map<String, TextureAtlasSprite> registered = register(names);
        Set<ResourceLocation> loaded = new HashSet<>();
        assertThat(preload(registered, loaded)).isEqualTo(16);
        assertThat(loaded).hasSize(names.size());
        int compared = 0;
        for (String name : names) {
            TextureAtlasSprite expected = vanilla(name);
            if (expected != null) {
                TextureAtlasSprite actual = registered.get("test:" + name);
                assertThat(frames(actual)).as(name).isDeepEqualTo(frames(expected));
                assertThat(List.of(actual.getIconWidth(), actual.getIconHeight()))
                        .as(name)
                        .containsExactly(expected.getIconWidth(), expected.getIconHeight());
                assertThat(actual.hasAnimationMetadata()).as(name).isEqualTo(expected.hasAnimationMetadata());
                compared++;
            }
        }
        // The tall one lacks its animation
        assertThat(compared).isEqualTo(names.size() - 2);
    }

    @Test
    void spritesAnotherLoaderOwnsAreLeftAlone() throws IOException {
        pack(Map.of("own.png", png(32, 32), "taken.png", png(16, 16), "custom.png", png(16, 16)));
        Map<String, TextureAtlasSprite> registered = register(List.of("own", "taken"));
        TextureAtlasSprite custom = new TextureAtlasSprite("test:custom") { };
        registered.put("test:custom", custom);
        ResourceLocation taken = new ResourceLocation("test:taken");
        Set<ResourceLocation> loaded = new HashSet<>(Set.of(taken));
        assertThat(preload(registered, loaded)).isEqualTo(32);
        assertThat(registered.get("test:own").getFrameCount()).isEqualTo(1);
        assertThat(registered.get("test:taken").getFrameCount()).isZero();
        assertThat(custom.getFrameCount()).isZero();
        // The subclass stays unmarked, so vanilla's own loop still loads it
        assertThat(loaded).containsExactlyInAnyOrder(new ResourceLocation("test:own"), taken);
    }

    @Test
    void packsThatCannotBeListedAreReadOnTheCallingThread() throws IOException {
        byte[] png = png(32, 32);
        IResourcePack foreign = mock(IResourcePack.class);
        java.util.concurrent.atomic.AtomicInteger inFlight = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger maxInFlight = new java.util.concurrent.atomic.AtomicInteger();
        when(foreign.getPackName()).thenReturn("foreign");
        when(foreign.resourceExists(any())).thenAnswer(call -> {
            int active = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(active, Math::max);
            try {
                return !call.getArgument(0).toString().endsWith(".mcmeta");
            } finally {
                inFlight.decrementAndGet();
            }
        });
        when(foreign.getInputStream(any())).thenAnswer(_ -> {
            int active = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(active, Math::max);
            try {
                return new ByteArrayInputStream(png);
            } finally {
                inFlight.decrementAndGet();
            }
        });
        serve(foreign);
        Map<String, TextureAtlasSprite> registered = register(List.of("a", "b"));
        preload(registered, new HashSet<>());
        assertThat(registered.values()).allMatch(sprite -> sprite.getIconWidth() == 32);
        assertThat(maxInFlight).hasValue(1);
    }

    @Test
    void corruptImagesFailWithAnIoException() throws IOException {
        byte[] png = png(16, 16);
        for (byte[] bytes : List.of(new byte[0], "<html>not found</html>".getBytes(UTF_8), new byte[64], Arrays.copyOf(
                        png, 12),
                Arrays.copyOf(png, 33))) {
            assertThatIOException().isThrownBy(() -> SpriteImage.read(new ByteArrayInputStream(bytes)));
        }
    }

    @Test
    void packedSpritesNeverOverlap() {
        List<Stitcher.Holder> holders = new ArrayList<>();
        for (int i = 0; i < 5_000; i++) {
            int side = 16 << random.nextInt(5);
            holders.add(i % 10 == 0 ? holder(8 + random.nextInt(120), 8 + random.nextInt(120)) : holder(side, side));
        }
        pack(holders);
    }

    /**
     * Vanilla's holder turns tall sprites on their side, which breaks the sprite's own coordinates.
     */
    @Test
    void aTallSpriteStaysUpright() {
        Stitcher.Holder tall = holder(16, 48);
        pack(List.of(tall, holder(32, 32)));
        assertThat(tall.isRotated()).isFalse();
        assertThat(List.of(tall.getWidth(), tall.getHeight())).containsExactly(16, 48);
    }

    private void serve(@Nullable IResourcePack pack) {
        manager.begin();
        if (pack != null) {
            manager.add(pack, Set.of("test"));
        }
        manager.publish(false);
    }

    private byte[] png(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int i = 0; i < width * height; i++) {
            // Some fully clear pixels, so mipmaps take the alpha blend
            image.setRGB(i % width, i / width, random.nextInt(4) == 0 ? 0 : random.nextInt());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private void pack(Map<String, byte[]> files) throws IOException {
        Path textures = Files.createDirectories(dir.resolve("assets/test/textures"));
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            Files.write(textures.resolve(file.getKey()), file.getValue());
        }
        serve(new FolderResourcePack(dir.toFile()));
    }

    private Map<String, TextureAtlasSprite> register(Iterable<String> names) {
        Map<String, TextureAtlasSprite> registered = new LinkedHashMap<>();
        for (String name : names) {
            registered.put("test:" + name, map.registerSprite(new ResourceLocation("test", name)));
        }
        return registered;
    }

    private int preload(Map<String, TextureAtlasSprite> registered, Set<ResourceLocation> loaded) {
        return StrataAtlas.preload(map, manager, new Stitcher(8192, 8192, 0, LEVELS), registered, loaded,
                Integer.MAX_VALUE, 1 << LEVELS);
    }

    /**
     * The steps {@code TextureMap.loadTexture} and {@code generateMipmaps} take for a plain sprite, one by one.
     *
     * @return null when vanilla wouldn't stitch the sprite
     */
    private @Nullable TextureAtlasSprite vanilla(String name) {
        TextureAtlasSprite sprite = new TextureAtlasSprite("test:" + name) { };
        ResourceLocation file = new ResourceLocation("test", "textures/" + name + ".png");
        try {
            PngSizeInfo size = PngSizeInfo.makeFromResource(manager.getResource(file));
            try (IResource resource = manager.getResource(file)) {
                sprite.loadSprite(size, resource.getMetadata("animation") != null);
            }
            try (IResource resource = manager.getResource(file)) {
                sprite.loadSpriteFrames(resource, LEVELS + 1);
            }
            sprite.generateMipmaps(LEVELS);
            return sprite;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private Stitcher.Holder holder(int width, int height) {
        TextureAtlasSprite sprite = map.registerSprite(new ResourceLocation("test", "s" + random.nextLong()));
        sprite.setIconWidth(width);
        sprite.setIconHeight(height);
        return new Stitcher.Holder(sprite, LEVELS);
    }

}
