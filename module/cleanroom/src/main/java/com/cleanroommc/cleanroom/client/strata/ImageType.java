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

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResourcePack;
import net.minecraft.client.resources.ResourcePackFileNotFoundException;
import net.minecraft.util.ResourceLocation;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.function.Function;

/**
 * The art a mod names for the mod list, read from its files and uploaded as a texture.
 */
enum ImageType {

    ICON("icon", ModEntry::icon) {

        @Override
        protected boolean validate(ModEntry mod, BufferedImage image) {
            if (image.getWidth() != image.getHeight()) {
                CleanroomLog.strata().warn("Invalid icon image for mod '{}': image must be a square", mod.id());
                return false;
            }
            return true;
        }

    },
    BANNER("banner", ModEntry::banner) {

        @Override
        protected @Nullable BufferedImage readImage(ModEntry mod, String resource) throws IOException {
            IResourcePack resourcePack = mod.resourcePack();
            if (resourcePack != null && !resource.startsWith("/")) {
                return resourcePack.getPackImage();
            }
            return super.readImage(mod, resource);
        }

    },
    BACKGROUND("background", ModEntry::background);

    private final String type;
    private final Function<ModEntry, @Nullable String> resourceLocator;

    ImageType(String type, Function<ModEntry, @Nullable String> resourceLocator) {
        this.type = type;
        this.resourceLocator = resourceLocator;
    }

    protected @Nullable BufferedImage readImage(ModEntry mod, String resource) throws IOException {
        String normalizedResource = resource.startsWith("/") ? resource : "/" + resource;
        try (InputStream is = ImageType.class.getResourceAsStream(normalizedResource)) {
            return is != null ? TextureUtil.readBufferedImage(is) : null;
        }
    }

    protected boolean validate(ModEntry mod, BufferedImage image) {
        return true;
    }

    /**
     * @return null when the mod names no such image, or a broken one
     */
    @Nullable
    ImageInfo load(ModEntry mod) {
        String resource = this.resourceLocator.apply(mod);
        if (resource == null || resource.isBlank()) {
            return null;
        }
        try {
            BufferedImage image = this.readImage(mod, resource);
            if (image == null) {
                CleanroomLog.strata()
                        .warn("Failed to locate {} image resource '{}' for mod '{}'", this.type, resource, mod.id());
                return null;
            }
            return this.validate(mod, image) ? this.registerTexture(mod, image) : null;
        } catch (ResourcePackFileNotFoundException e) {
            // Remove stack trace if getPackImage errored
            CleanroomLog.strata()
                    .warn("Failed to locate {} image {} for mod '{}'", this.type, e.getMessage(), mod.id());
        } catch (IOException e) {
            CleanroomLog.strata()
                    .warn("Failed to load {} image resource '{}' for mod '{}'", this.type, resource, mod.id(), e);
        }
        return null;
    }

    private ImageInfo registerTexture(ModEntry mod, BufferedImage image) {
        ResourceLocation id = new ResourceLocation("cleanroom", this.type + "/" + mod.id());
        Minecraft.getMinecraft().getTextureManager().loadTexture(id, new DynamicTexture(image));
        return new ImageInfo(id, image.getWidth(), image.getHeight());
    }

}
