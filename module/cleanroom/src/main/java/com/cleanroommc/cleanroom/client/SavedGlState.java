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

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * The GL state a frame drawn in the middle of other work changes. It is read from GL and put back through
 * {@link GlStateManager}, so its cache and GL agree afterwards.
 */
final class SavedGlState {

    private final boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
    private final boolean alpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
    private final boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
    private final boolean lighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
    private final boolean fog = GL11.glIsEnabled(GL11.GL_FOG);
    private final boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
    private final boolean colorMaterial = GL11.glIsEnabled(GL11.GL_COLOR_MATERIAL);
    private final int blendSource = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
    private final int blendDest = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
    private final int blendSourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
    private final int blendDestAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
    private final int alphaFunc = GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC);
    private final float alphaRef = GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF);
    private final boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
    private final IntBuffer colorMask = ints(GL11.GL_COLOR_WRITEMASK);
    private final IntBuffer viewport = ints(GL11.GL_VIEWPORT);
    private final FloatBuffer color = BufferUtils.createFloatBuffer(16);
    private final int matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
    private final int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
    private final int framebuffer;
    /**
     * Whether the game's framebuffer was bound, which a window resize during the frame replaces
     */
    private final boolean gameFramebuffer;
    private final int width;
    private final int height;
    /**
     * Of the default texture unit, which the frame draws with
     */
    private final boolean texture2d;
    private final int texture;

    private SavedGlState(Framebuffer game) {
        GlStateManager.getFloat(GL11.GL_CURRENT_COLOR, color);
        framebuffer = OpenGlHelper.isFramebufferEnabled() ? GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING) : 0;
        gameFramebuffer = framebuffer != 0 && framebuffer == game.framebufferObject;
        width = game.framebufferWidth;
        height = game.framebufferHeight;
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        texture2d = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.pushMatrix();
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.pushMatrix();
    }

    /**
     * Also selects the default texture unit for the frame.
     */
    static SavedGlState save(Framebuffer game) {
        return new SavedGlState(game);
    }

    private static void set(boolean enabled, Runnable enable, Runnable disable) {
        (enabled ? enable : disable).run();
    }

    private static IntBuffer ints(int name) {
        IntBuffer out = BufferUtils.createIntBuffer(16);
        GlStateManager.glGetInteger(name, out);
        return out;
    }

    /**
     * @param game the game's framebuffer, as the frame left it
     */
    void restore(Framebuffer game) {
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.popMatrix();
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.popMatrix();
        GlStateManager.matrixMode(matrixMode);
        if (OpenGlHelper.isFramebufferEnabled()) {
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER,
                    gameFramebuffer ? game.framebufferObject : framebuffer);
        }
        if (gameFramebuffer && (game.framebufferWidth != width || game.framebufferHeight != height)) {
            GlStateManager.viewport(0, 0, game.framebufferWidth, game.framebufferHeight);
        } else {
            GlStateManager.viewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        }
        set(blend, GlStateManager::enableBlend, GlStateManager::disableBlend);
        set(alpha, GlStateManager::enableAlpha, GlStateManager::disableAlpha);
        set(depth, GlStateManager::enableDepth, GlStateManager::disableDepth);
        set(lighting, GlStateManager::enableLighting, GlStateManager::disableLighting);
        set(fog, GlStateManager::enableFog, GlStateManager::disableFog);
        set(cull, GlStateManager::enableCull, GlStateManager::disableCull);
        set(colorMaterial, GlStateManager::enableColorMaterial, GlStateManager::disableColorMaterial);
        GlStateManager.tryBlendFuncSeparate(blendSource, blendDest, blendSourceAlpha, blendDestAlpha);
        GlStateManager.alphaFunc(alphaFunc, alphaRef);
        GlStateManager.depthMask(depthMask);
        GlStateManager.colorMask(colorMask.get(0) != 0, colorMask.get(1) != 0, colorMask.get(2) != 0,
                colorMask.get(3) != 0);
        GlStateManager.color(color.get(0), color.get(1), color.get(2), color.get(3));
        GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        set(texture2d, GlStateManager::enableTexture2D, GlStateManager::disableTexture2D);
        GlStateManager.bindTexture(texture);
        GlStateManager.setActiveTexture(activeTexture);
    }

}
