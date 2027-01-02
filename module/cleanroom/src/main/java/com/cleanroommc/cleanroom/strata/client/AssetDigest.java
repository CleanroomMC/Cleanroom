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

import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.strata.event.StrataReloadedEvent;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Mapping;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.ItemModelMesher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.registry.IRegistry;
import net.minecraftforge.client.ItemModelMesherForge;
import net.minecraftforge.client.event.ModelBakeEvent;
import net.minecraftforge.fml.common.registry.ForgeRegistries;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.io.IOException;
import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Writes the baked models, the model each item's mesher picks, the blocks atlas and its sprites to the file
 * {@code cleanroom.assets.digest} names (or {@code assets-digest.txt} when set to {@code true}), once client Strata
 * loading finishes after models bake, before any animation ticks. Two launches loaded the same assets when their files
 * are equal.
 */
public final class AssetDigest {

    private static final String DEFAULT_FILE = "assets-digest.txt";
    private static final EnumFacing[] SIDES = {
            null, EnumFacing.DOWN, EnumFacing.UP, EnumFacing.NORTH, EnumFacing.SOUTH, EnumFacing.WEST, EnumFacing.EAST
    };

    private static @Nullable String path;
    private static @Nullable IRegistry<ModelResourceLocation, IBakedModel> models;
    private static boolean initialized;
    private static boolean written;

    private AssetDigest() { }

    public static void init() {
        init(System.getProperty("cleanroom.assets.digest"));
    }

    public static void init(@Nullable String target) {
        if (target == null || target.isBlank() || "false".equalsIgnoreCase(target)) {
            return;
        }
        path = "true".equalsIgnoreCase(target) ? DEFAULT_FILE : target;
        if (!initialized) {
            initialized = true;
            Events.on(ModelBakeEvent.class).at(Priority.LOWEST).listen(AssetDigest::bake);
            Events.on(StrataReloadedEvent.class).at(Priority.LOWEST).listen(AssetDigest::reloaded);
        }
    }

    private static void bake(ModelBakeEvent event) {
        models = event.getModelRegistry();
    }

    private static void reloaded(StrataReloadedEvent event) {
        String output = path;
        if (written || output == null || !event.side().isClient() || models == null) {
            return;
        }
        written = true;
        long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
        try (PrintWriter out = new PrintWriter(Files.newBufferedWriter(Path.of(output)))) {
            write(out);
        } catch (IOException e) {
            CleanroomLog.strata().error("Failed to write the asset digest to {}", output, e);
            return;
        }
        CleanroomLog.strata().info("Wrote the asset digest to {}, {} ms after the JVM started", output, uptime);
    }

    private static void write(PrintWriter out) {
        List<ModelResourceLocation> keys = new ArrayList<>(models.getKeys());
        keys.sort(Comparator.comparing(ModelResourceLocation::toString));
        out.println("models " + keys.size());
        for (ModelResourceLocation key : keys) {
            IBakedModel model = models.getObject(key);
            out.println(key + " " + model.getClass().getName() + " " + quads(model));
        }
        ItemModelMesher mesher = Minecraft.getMinecraft().getRenderItem().getItemModelMesher();
        IBakedModel missing = mesher.getModelManager().getMissingModel();
        List<String> items = new ArrayList<>();
        for (Item item : ForgeRegistries.ITEMS) {
            String model;
            try {
                ItemStack stack = new ItemStack(item);
                IBakedModel found = mesher.getItemModel(stack);
                model = (found == missing ? "missing" : found.getClass().getName()) + " "
                        + ((ItemModelMesherForge) mesher).getLocation(stack);
            } catch (RuntimeException e) {
                model = "error " + e;
            }
            items.add(item.getRegistryName() + " " + model);
        }
        items.sort(null);
        out.println("items " + items.size());
        items.forEach(out::println);
        int texture = Minecraft.getMinecraft().getTextureMapBlocks().getGlTextureId();
        GlStateManager.bindTexture(texture);
        int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
        int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
        IntBuffer buffer = BufferUtils.createIntBuffer(width * height);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buffer);
        int[] pixels = new int[width * height];
        buffer.get(pixels);
        out.println("atlas " + width + "x" + height + " " + Integer.toHexString(Arrays.hashCode(pixels)));
        Map<String, TextureAtlasSprite> uploaded = uploaded();
        out.println("sprites " + uploaded.size());
        for (TextureAtlasSprite sprite : uploaded.entrySet()
                .stream()
                .sorted(Map.Entry.comparingByKey())
                .map(Map.Entry::getValue)
                .toList()) {
            int x = sprite.getOriginX();
            int y = sprite.getOriginY();
            int hash = 1;
            for (int row = y; row < y + sprite.getIconHeight() && row < height; row++) {
                for (int column = x; column < x + sprite.getIconWidth() && column < width; column++) {
                    hash = 31 * hash + pixels[row * width + column];
                }
            }
            out.println(sprite.getIconName() + " " + x + "," + y + " " + sprite.getIconWidth() + "x"
                            + sprite.getIconHeight() + " " + sprite.getFrameCount() + " " + sprite.getClass().getName()
                            + " " + Integer.toHexString(hash));
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, TextureAtlasSprite> uploaded() {
        ImagineBreaker breaker = Index.get();
        Field uploaded = breaker.declaredField(TextureMap.class, Mapping.name("mapUploadedSprites", "field_94252_e"));
        return (Map<String, TextureAtlasSprite>) breaker.get(Minecraft.getMinecraft().getTextureMapBlocks(), uploaded);
    }

    private static String quads(IBakedModel model) {
        long hash = 1;
        int count = 0;
        try {
            TextureAtlasSprite particle = model.getParticleTexture();
            if (particle != null) {
                hash = 31 * hash + particle.getIconName().hashCode();
            }
            for (EnumFacing side : SIDES) {
                for (BakedQuad quad : model.getQuads(null, side, 0L)) {
                    count++;
                    hash = 31 * hash + Arrays.hashCode(quad.getVertexData());
                    hash = 31 * hash + quad.getTintIndex();
                    hash = 31 * hash + quad.getFace().ordinal();
                    TextureAtlasSprite sprite = quad.getSprite();
                    if (sprite != null) {
                        hash = 31 * hash + sprite.getIconName().hashCode();
                    }
                }
            }
        } catch (Throwable t) {
            return "error " + t.getClass().getName();
        }
        return count + " " + Long.toHexString(hash);
    }

}
