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
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.common.base.Throwables;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.data.TextureMetadataSection;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/**
 * The PNGs behind a resource reload's {@code SimpleTexture}s, read and decoded on workers before {@code TextureManager}
 * reloads them one by one on the client thread, which then only uploads.
 * <p>
 * Only exact {@code SimpleTexture}s take part, since subclasses load their own way.
 */
public final class StandaloneTextures {

    private static final int[] ARGB_MASKS = { 0xFF0000, 0xFF00, 0xFF, 0xFF000000 };
    /**
     * Client thread only
     */
    private static final Obj2ObjMap<ResourceLocation, Future<Decoded>> DECODED = Obj2ObjMap.create();

    private static @Nullable IResourceManager decodedFrom;

    private StandaloneTextures() { }

    /**
     * {@code TextureManager.onResourceManagerReload}, before it reloads each texture.
     */
    public static void preload(IResourceManager manager, Map<ResourceLocation, ITextureObject> textures) {
        clear();
        if (Parallelism.serial()) {
            return;
        }
        List<ResourceLocation> locations = new ArrayList<>();
        textures.forEach((location, texture) -> {
            if (texture.getClass() == SimpleTexture.class) {
                locations.add(location);
            }
        });
        if (locations.size() < 2) {
            return;
        }
        // Another manager may not take reads from workers, so this thread reads for them
        boolean readHere = StrataResourceManager.of(manager) == null;
        try (ExecutorService executor = Parallelism.pool("cleanroom-strata-textures", Math.min(locations.size(),
                        Parallelism.threads()))) {
            for (ResourceLocation location : locations) {
                if (!readHere) {
                    DECODED.put(location, executor.submit(() -> read(manager, location).call()));
                    continue;
                }
                try {
                    DECODED.put(location, executor.submit(read(manager, location)));
                } catch (IOException | RuntimeException e) {
                    DECODED.put(location, CompletableFuture.failedFuture(e));
                }
            }
        }
        decodedFrom = manager;
    }

    /**
     * {@code SimpleTexture.loadTexture}, after it deleted its old texture. Uploads what {@link #preload} decoded for
     * it, or throws what vanilla's own read would have thrown.
     *
     * @return false when nothing was decoded for this texture from {@code manager}, so vanilla loads it
     */
    public static boolean upload(SimpleTexture texture, IResourceManager manager, ResourceLocation location)
            throws IOException {
        if (manager != decodedFrom) {
            return false;
        }
        Future<Decoded> task = DECODED.remove(location);
        if (task == null) {
            return false;
        }
        Decoded decoded;
        try {
            decoded = task.get();
        } catch (ExecutionException e) {
            Throwables.throwIfInstanceOf(e.getCause(), IOException.class);
            Throwables.throwIfUnchecked(e.getCause());
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while a texture decoded", e);
        }
        TextureUtil.uploadTextureImageAllocate(texture.getGlTextureId(), decoded.image(), decoded.blur(),
                decoded.clamp());
        return true;
    }

    /**
     * {@code BufferedImage.getRGB} for {@code rows} whole rows from {@code y}. The byte layouts ImageIO reads most PNGs
     * into are copied from their bytes, where {@code getRGB} converts each pixel through a colour model.
     */
    public static void argb(BufferedImage image, int y, int rows, int[] out) {
        int width = image.getWidth();
        WritableRaster raster = image.getRaster();
        ColorModel colours = image.getColorModel();
        int bands = raster.getNumBands();
        boolean palette = colours instanceof IndexColorModel && bands == 1;
        boolean direct = colours instanceof ComponentColorModel
                && colours.getColorSpace().isCS_sRGB()
                && !colours.isAlphaPremultiplied()
                && bands == (colours.hasAlpha() ? 4 : 3);
        if (!palette && !direct
                || raster.getParent() != null
                || !(raster.getDataBuffer() instanceof DataBufferByte buffer)
                || buffer.getNumBanks() != 1
                || buffer.getOffset() != 0
                || !(raster.getSampleModel() instanceof ComponentSampleModel layout)) {
            image.getRGB(0, y, width, rows, out, 0, width);
            return;
        }
        byte[] bytes = buffer.getData();
        int[] offsets = layout.getBandOffsets();
        int step = layout.getPixelStride();
        int[] argb = new int[256];
        if (palette) {
            ((IndexColorModel) colours).getRGBs(argb);
        }
        for (int row = 0; row < rows; row++) {
            int at = (y + row) * layout.getScanlineStride();
            int to = row * width;
            int end = to + width;
            if (palette) {
                for (at += offsets[0]; to < end; to++,at += step) {
                    out[to] = argb[bytes[at] & 0xFF];
                }
                continue;
            }
            for (; to < end; to++,at += step) {
                out[to] = (bands == 4 ? bytes[at + offsets[3]] & 0xFF : 0xFF) << 24
                        | (bytes[at + offsets[0]] & 0xFF) << 16 | (bytes[at + offsets[1]] & 0xFF) << 8
                        | bytes[at + offsets[2]] & 0xFF;
            }
        }
    }

    /**
     * After {@code TextureManager} reloaded every texture, dropping anything it skipped.
     */
    public static void clear() {
        DECODED.clear();
        decodedFrom = null;
    }

    /**
     * @return the step that decodes what was read
     */
    private static Callable<Decoded> read(IResourceManager manager, ResourceLocation location) throws IOException {
        byte[] bytes;
        boolean blur = false;
        boolean clamp = false;
        try (IResource resource = manager.getResource(location)) {
            bytes = resource.getInputStream().readAllBytes();
            if (resource.hasMetadata()) {
                try {
                    TextureMetadataSection section = resource.getMetadata("texture");
                    if (section != null) {
                        blur = section.getTextureBlur();
                        clamp = section.getTextureClamp();
                    }
                } catch (RuntimeException e) {
                    CleanroomLog.strata().warn("Failed reading metadata of: {}", location, e);
                }
            }
        }
        boolean blurred = blur;
        boolean clamped = clamp;
        return () -> decode(bytes, blurred, clamped);
    }

    private static Decoded decode(byte[] bytes, boolean blur, boolean clamp) throws IOException {
        SpriteImage sprite = SpriteImage.read(new ByteArrayInputStream(bytes));
        int width = sprite.width();
        // Vanilla uploads through getRGB, which reads these pixels back unchanged
        WritableRaster raster = Raster.createPackedRaster(new DataBufferInt(sprite.argb(), sprite.argb().length), width,
                sprite.height(), width, ARGB_MASKS, null);
        return new Decoded(new BufferedImage(ColorModel.getRGBdefault(), raster, false, null), blur, clamp);
    }

    private record Decoded(BufferedImage image, boolean blur, boolean clamp) { }

}
