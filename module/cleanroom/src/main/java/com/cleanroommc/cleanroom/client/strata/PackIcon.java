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

import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.apache.commons.io.function.IOSupplier;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.io.IOException;

/**
 * A pack icon that is uploaded when it is first drawn, and again when it is drawn after a {@link #release}.
 */
final class PackIcon {

    static final ResourceLocation UNKNOWN = new ResourceLocation("textures/misc/unknown_pack.png");

    private final String pack;
    private final IOSupplier<@Nullable BufferedImage> source;

    private @Nullable ResourceLocation location;

    /**
     * @param pack named in the log when its icon is broken
     */
    PackIcon(String pack, IOSupplier<@Nullable BufferedImage> source) {
        this.pack = pack;
        this.source = source;
    }

    void bind(TextureManager textures) {
        if (this.location == null) {
            this.location = this.upload(textures);
        }
        textures.bindTexture(this.location);
    }

    void release(TextureManager textures) {
        if (this.location != null && this.location != UNKNOWN) {
            textures.deleteTexture(this.location);
        }
        this.location = null;
    }

    private ResourceLocation upload(TextureManager textures) {
        try {
            BufferedImage image = this.source.get();
            if (image != null) {
                return textures.getDynamicTextureLocation("cleanroom_strata_pack", new DynamicTexture(image));
            }
        } catch (IOException | RuntimeException e) {
            CleanroomLog.strata().warn("Couldn't read the icon of pack {}: {}", this.pack, e.toString());
        }
        return UNKNOWN;
    }

}
