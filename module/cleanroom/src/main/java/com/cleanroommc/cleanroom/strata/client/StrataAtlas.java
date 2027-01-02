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
import com.cleanroommc.cleanroom.util.CleanroomLog;
import zone.rong.imaginebreaker.Index;

import org.apache.commons.io.IOUtils;
import org.apache.commons.io.function.IOSupplier;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.texture.PngSizeInfo;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.data.IMetadataSection;
import net.minecraft.crash.CrashReport;
import net.minecraft.crash.CrashReportCategory;
import net.minecraft.util.ReportedException;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.MathHelper;
import net.minecraftforge.fml.client.FMLClientHandler;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The parallel half of {@code TextureMap.loadTextureAtlas}.
 * <p>
 * A sprite whose class is exactly {@link TextureAtlasSprite} has no dependencies. When it also has no custom loader and
 * no mod loaded it first, it reads its PNG once and decodes, splits frames and mipmaps on a worker. The client thread then reports each result as vanilla's
 * loop would, in registration order, and leaves subclasses and custom loaders to that loop.
 */
public final class StrataAtlas {

    private StrataAtlas() { }

    /**
     * Loads every plain sprite, adds the ones that loaded to {@code stitcher} and marks every one as loaded.
     *
     * @param smallest the smallest sprite side so far
     * @param mipSize  {@code 1 << mipmapLevels}
     * @return the smallest sprite side, plain sprites included
     */
    public static int preload(TextureMap map, IResourceManager manager, Stitcher stitcher,
            Map<String, TextureAtlasSprite> registered, Set<ResourceLocation> loaded, int smallest, int mipSize) {
        List<TextureAtlasSprite> sprites = new ArrayList<>();
        for (TextureAtlasSprite sprite : registered.values()) {
            if (sprite.getClass() == TextureAtlasSprite.class
                    && !loaded.contains(new ResourceLocation(sprite.getIconName()))
                    && !sprite.hasCustomLoader(manager, map.getSpriteLocation(sprite))) {
                sprites.add(sprite);
            }
        }
        if (sprites.isEmpty()) {
            return smallest;
        }

        // Its static init makes the missing texture through GL, so it must run here before any worker touches it
        Index.get().ensureInitialized(TextureUtil.class);

        int levels = map.getMipmapLevels();
        Outcome[] outcomes = new Outcome[sprites.size()];
        // Another manager may not take reads from workers, so this thread reads for them
        boolean readHere = !Parallelism.serial() && StrataResourceManager.of(manager) == null;
        List<IOSupplier<SpriteInput>> inputs = new ArrayList<>(outcomes.length);
        for (TextureAtlasSprite sprite : sprites) {
            ResourceLocation file = map.getSpriteLocation(sprite);
            inputs.add(readHere ? readNow(manager, file) : () -> read(manager, file));
        }
        AtomicInteger cursor = new AtomicInteger();
        AtomicReference<@Nullable Error> fatal = new AtomicReference<>();
        Runnable load = () -> {
            for (int i = cursor.getAndIncrement();
                    i < outcomes.length && fatal.get() == null;
                    i = cursor.getAndIncrement()) {
                TextureAtlasSprite sprite = sprites.get(i);
                try {
                    outcomes[i] = load(inputs.get(i), sprite, map.getSpriteLocation(sprite), levels);
                } catch (Error e) {
                    fatal.compareAndSet(null, e);
                }
            }
        };
        if (Parallelism.serial()) {
            load.run();
        } else {
            int threads = Math.min(outcomes.length, Parallelism.threads());
            try (ExecutorService executor = Parallelism.pool("cleanroom-strata-atlas", threads)) {
                for (int i = 0; i < threads; i++) {
                    executor.execute(load);
                }
            }
        }
        if (fatal.get() != null) {
            throw fatal.get();
        }
        for (int i = 0; i < sprites.size(); i++) {
            TextureAtlasSprite sprite = sprites.get(i);
            ResourceLocation file = map.getSpriteLocation(sprite);
            loaded.add(new ResourceLocation(sprite.getIconName()));
            Outcome outcome = outcomes[i];
            switch (outcome.kind()) {
                case MISSING -> FMLClientHandler.instance().trackMissingTexture(file);
                case BROKEN -> FMLClientHandler.instance().trackBrokenTexture(file, outcome.error());
                case FATAL -> throw outcome.fatal();
                case UNFRAMED, LOADED -> {
                    smallest = Math.min(smallest, Math.min(sprite.getIconWidth(), sprite.getIconHeight()));
                    int largest = Math.min(Integer.lowestOneBit(sprite.getIconWidth()),
                            Integer.lowestOneBit(sprite.getIconHeight()));
                    if (largest < mipSize) {
                        CleanroomLog.strata()
                                .warn("Texture {} with size {}x{} will have visual artifacts at mip level "
                                                + "{}, it can only support level {}. Please report to the mod author "
                                                + "that the texture should be some multiple of 16x16.",
                                        file, sprite.getIconWidth(), sprite.getIconHeight(), MathHelper.log2(mipSize),
                                        MathHelper.log2(largest));
                    }
                    if (outcome.kind() == Kind.LOADED) {
                        stitcher.addSprite(sprite);
                    }
                }
                default -> throw new IllegalArgumentException("Unknown outcome " + outcome.kind());
            }
        }
        return smallest;
    }

    /**
     * The one read of {@code file}, with its animation metadata already out of the resource.
     */
    private static SpriteInput read(IResourceManager manager, ResourceLocation file) throws IOException {
        IResource resource = null;
        try {
            resource = manager.getResource(file);
            byte[] bytes = resource.getInputStream().readAllBytes();
            IMetadataSection animation = resource.getMetadata("animation");
            return new SpriteInput(resource.getResourceLocation(), resource.getResourcePackName(),
                    resource.hasMetadata(), animation, bytes);
        } finally {
            IOUtils.closeQuietly(resource);
        }
    }

    private static IOSupplier<SpriteInput> readNow(IResourceManager manager, ResourceLocation file) {
        try {
            SpriteInput input = read(manager, file);
            return () -> input;
        } catch (RuntimeException | IOException e) {
            return () -> {
                throw e;
            };
        }
    }

    /**
     * Vanilla's steps in its order, with each failure handled as vanilla handles it.
     */
    private static Outcome load(IOSupplier<SpriteInput> read, TextureAtlasSprite sprite, ResourceLocation file,
            int levels) {
        SpriteInput input;
        try {
            input = read.get();
            sprite.loadSprite(new PngSizeInfo(new ByteArrayInputStream(input.bytes())), input.animation() != null);
        } catch (RuntimeException | IOException e) {
            return e instanceof RuntimeException
                    ? new Outcome(Kind.BROKEN, e.getMessage(), null)
                    : new Outcome(Kind.MISSING, null, null);
        }
        try {
            sprite.loadSpriteFrames(input, levels + 1);
        } catch (RuntimeException e) {
            CleanroomLog.strata().error("Unable to parse metadata from {}", file, e);
            return new Outcome(Kind.UNFRAMED, null, null);
        } catch (IOException e) {
            CleanroomLog.strata().error("Using missing texture, unable to load {}", file, e);
            return new Outcome(Kind.UNFRAMED, null, null);
        }
        try {
            sprite.generateMipmaps(levels);
        } catch (Throwable t) {
            CrashReport report = CrashReport.makeCrashReport(t, "Applying mipmap");
            CrashReportCategory category = report.makeCategory("Sprite being mipmapped");
            category.addDetail("Sprite name", sprite::getIconName);
            category.addDetail("Sprite size", () -> sprite.getIconWidth() + " x " + sprite.getIconHeight());
            category.addDetail("Sprite frames", () -> sprite.getFrameCount() + " frames");
            category.addCrashSection("Mipmap levels", levels);
            return new Outcome(Kind.FATAL, null, new ReportedException(report));
        }
        return new Outcome(Kind.LOADED, null, null);
    }

    private enum Kind {

        /**
         * Stitched
         */
        LOADED,
        /**
         * Sized, so it counts toward the smallest side, but its frames failed and it isn't stitched
         */
        UNFRAMED,
        MISSING,
        BROKEN,
        FATAL

    }

    private record Outcome(Kind kind, @Nullable String error, @Nullable ReportedException fatal) { }

    /**
     * The resource again over bytes already read, so the frames come from the same read.
     */
    private record SpriteInput(ResourceLocation location,
            String packName,
            boolean metadata,
            @Nullable IMetadataSection animation,
            byte[] bytes) implements IResource {

        @Override
        public ResourceLocation getResourceLocation() {
            return location;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(bytes) {

                @Override
                public synchronized byte[] readAllBytes() {
                    if (pos == 0 && count == buf.length) {
                        pos = count;
                        return buf;
                    }
                    return super.readAllBytes();
                }

            };
        }

        @Override
        public boolean hasMetadata() {
            return metadata;
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T extends IMetadataSection> @Nullable T getMetadata(String section) {
            return "animation".equals(section) ? (T) animation : null;
        }

        @Override
        public String getResourcePackName() {
            return packName;
        }

        @Override
        public void close() { }

    }

}
