/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.client.render;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureMap;
import org.lwjgl.opengl.GL11;

/**
 * Guards legacy OpenGL matrix stacks, block atlas filter state, lightmap coordinates, and the shared
 * {@link BufferBuilder} around a render call that may throw midway through drawing.
 *
 * <p>Call {@link #complete()} when the guarded render finishes normally; if the block unwinds without
 * completing, {@link #close()} aborts any open {@link BufferBuilder}, unwinds leaked matrix stack frames,
 * and restores atlas and OpenGL pipeline state.
 */
public final class RenderStateGuard implements AutoCloseable {

    private final Backend backend;
    private final int matrixMode;
    private final int modelviewDepth;
    private final int projectionDepth;
    private final int textureDepth;
    private final float lastBrightnessX;
    private final float lastBrightnessY;
    private final @Nullable AbstractTexture blockAtlas;
    private final boolean atlasBlur;
    private final boolean atlasMipmap;
    private final boolean atlasBlurLast;
    private final boolean atlasMipmapLast;

    private boolean completed;
    private boolean closed;

    private RenderStateGuard(Backend backend) {
        this.backend = backend;
        this.matrixMode = backend.getMatrixMode();
        this.modelviewDepth = backend.getMatrixStackDepth(GL11.GL_MODELVIEW_STACK_DEPTH);
        this.projectionDepth = backend.getMatrixStackDepth(GL11.GL_PROJECTION_STACK_DEPTH);
        this.textureDepth = backend.getMatrixStackDepth(GL11.GL_TEXTURE_STACK_DEPTH);
        this.lastBrightnessX = backend.getLastBrightnessX();
        this.lastBrightnessY = backend.getLastBrightnessY();
        this.blockAtlas = backend.getBlockAtlas();
        if (this.blockAtlas != null) {
            this.atlasBlur = this.blockAtlas.blur;
            this.atlasMipmap = this.blockAtlas.mipmap;
            this.atlasBlurLast = this.blockAtlas.blurLast;
            this.atlasMipmapLast = this.blockAtlas.mipmapLast;
        } else {
            this.atlasBlur = false;
            this.atlasMipmap = false;
            this.atlasBlurLast = false;
            this.atlasMipmapLast = false;
        }

        if (this.matrixMode != GL11.GL_MODELVIEW) {
            backend.matrixMode(GL11.GL_MODELVIEW);
        }
        backend.pushMatrix();
        if (this.matrixMode != GL11.GL_MODELVIEW) {
            backend.matrixMode(this.matrixMode);
        }
    }

    /**
     * Captures the current render state and pushes a guard frame on the modelview matrix stack.
     *
     * @param mc the Minecraft client instance
     * @return an active render state guard
     */
    public static RenderStateGuard begin(Minecraft mc) {
        return begin(mc.getTextureManager());
    }

    /**
     * Captures the current render state and pushes a guard frame on the modelview matrix stack.
     *
     * @param textureManager the texture manager used to look up and rebind the block atlas, if available
     * @return an active render state guard
     */
    public static RenderStateGuard begin(@Nullable TextureManager textureManager) {
        return begin(new GlBackend(textureManager));
    }

    static RenderStateGuard begin(Backend backend) {
        return new RenderStateGuard(backend);
    }

    /**
     * Marks the guarded render call as having finished normally so {@link #close()} only pops the guard matrix.
     */
    public void complete() {
        this.completed = true;
    }

    /**
     * Finishes the guard scope, either popping the guard matrix on normal completion or recovering leaked
     * {@link BufferBuilder}, matrix stack, atlas, and OpenGL pipeline state on abnormal exit.
     */
    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;

        if (this.completed) {
            this.backend.matrixMode(GL11.GL_MODELVIEW);
            this.backend.popMatrix();
            if (this.matrixMode != GL11.GL_MODELVIEW) {
                this.backend.matrixMode(this.matrixMode);
            }
            return;
        }

        this.recover();
    }

    private void recover() {
        BufferBuilder buffer = this.backend.getBufferBuilder();
        if (buffer != null) {
            if (buffer.isDrawing) {
                if (buffer.getVertexFormat() != null) {
                    buffer.finishDrawing();
                } else {
                    buffer.isDrawing = false;
                }
                buffer.reset();
            }
            buffer.setTranslation(0.0D, 0.0D, 0.0D);
        }

        this.unwindMatrixStack(GL11.GL_MODELVIEW, GL11.GL_MODELVIEW_STACK_DEPTH, this.modelviewDepth);
        this.unwindMatrixStack(GL11.GL_PROJECTION, GL11.GL_PROJECTION_STACK_DEPTH, this.projectionDepth);
        this.unwindMatrixStack(GL11.GL_TEXTURE, GL11.GL_TEXTURE_STACK_DEPTH, this.textureDepth);
        this.backend.matrixMode(this.matrixMode);

        this.backend.restoreDefaultActiveTexture();
        if (this.blockAtlas != null) {
            this.backend.bindBlockAtlas();
            this.blockAtlas.setBlurMipmapDirect(this.atlasBlur, this.atlasMipmap);
            this.blockAtlas.blurLast = this.atlasBlurLast;
            this.blockAtlas.mipmapLast = this.atlasMipmapLast;
        }

        this.backend.restoreLightmapCoords(this.lastBrightnessX, this.lastBrightnessY);
        this.backend.restoreGuiPipelineState();
    }

    private void unwindMatrixStack(int mode, int depthQuery, int targetDepth) {
        int currentDepth = this.backend.getMatrixStackDepth(depthQuery);
        if (currentDepth > targetDepth) {
            this.backend.matrixMode(mode);
            for (int depth = currentDepth; depth > targetDepth; depth--) {
                this.backend.popMatrix();
            }
        }
    }

    interface Backend {

        int getMatrixMode();

        int getMatrixStackDepth(int depthQuery);

        void matrixMode(int mode);

        void pushMatrix();

        void popMatrix();

        @Nullable
        BufferBuilder getBufferBuilder();

        @Nullable
        AbstractTexture getBlockAtlas();

        void restoreDefaultActiveTexture();

        void bindBlockAtlas();

        float getLastBrightnessX();

        float getLastBrightnessY();

        void restoreLightmapCoords(float x, float y);

        void restoreGuiPipelineState();

    }

    private static final class GlBackend implements Backend {

        private final @Nullable TextureManager textureManager;

        private GlBackend(@Nullable TextureManager textureManager) {
            this.textureManager = textureManager;
        }

        @Override
        public int getMatrixMode() {
            return GlStateManager.glGetInteger(GL11.GL_MATRIX_MODE);
        }

        @Override
        public int getMatrixStackDepth(int depthQuery) {
            return GlStateManager.glGetInteger(depthQuery);
        }

        @Override
        public void matrixMode(int mode) {
            GlStateManager.matrixMode(mode);
        }

        @Override
        public void pushMatrix() {
            GlStateManager.pushMatrix();
        }

        @Override
        public void popMatrix() {
            GlStateManager.popMatrix();
        }

        @Override
        public BufferBuilder getBufferBuilder() {
            return Tessellator.getInstance().getBuffer();
        }

        @Override
        public @Nullable
        AbstractTexture getBlockAtlas() {
            if (this.textureManager == null) {
                return null;
            }
            ITextureObject texture = this.textureManager.getTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            return texture instanceof AbstractTexture atlas ? atlas : null;
        }

        @Override
        public void restoreDefaultActiveTexture() {
            GlStateManager.setActiveTexture(OpenGlHelper.defaultTexUnit);
        }

        @Override
        public void bindBlockAtlas() {
            if (this.textureManager != null) {
                this.textureManager.bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            }
        }

        @Override
        public float getLastBrightnessX() {
            return OpenGlHelper.lastBrightnessX;
        }

        @Override
        public float getLastBrightnessY() {
            return OpenGlHelper.lastBrightnessY;
        }

        @Override
        public void restoreLightmapCoords(float x, float y) {
            OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, x, y);
        }

        @Override
        public void restoreGuiPipelineState() {
            GlStateManager.enableTexture2D();
            GlStateManager.depthMask(true);
            GlStateManager.depthFunc(GL11.GL_LEQUAL);
            GlStateManager.cullFace(GlStateManager.CullFace.BACK);
            GlStateManager.enableCull();
            GlStateManager.disableAlpha();
            GlStateManager.alphaFunc(GL11.GL_GREATER, 0.1F);
            GlStateManager.disableBlend();
            GlStateManager.tryBlendFuncSeparate(
                GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ZERO
            );
            GlStateManager.shadeModel(GL11.GL_FLAT);
            GlStateManager.colorMask(true, true, true, true);
            GlStateManager.disableFog();
            GlStateManager.disableNormalize();
            GlStateManager.disablePolygonOffset();
            GlStateManager.disableColorLogic();
            GlStateManager.disableLighting();
            GlStateManager.disableRescaleNormal();
            GlStateManager.resetColor();
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        }

    }

}
