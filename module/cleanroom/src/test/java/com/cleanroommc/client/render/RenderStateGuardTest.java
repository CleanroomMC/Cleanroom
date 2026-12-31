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

import org.junit.jupiter.api.Test;

import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.crash.CrashReport;
import net.minecraft.util.ReportedException;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

public class RenderStateGuardTest {

    @Test
    void recoversOpenBufferBuilderAndLeakedStateAfterMidDrawException() {
        BufferBuilder buffer = new BufferBuilder(256);
        TestAtlas atlas = new TestAtlas(false, true, false, false);
        FakeBackend backend = new FakeBackend(buffer, atlas, GL11.GL_MODELVIEW, 1, 1, 1, 240.0F, 200.0F);

        assertThatCode(() -> {
            try (RenderStateGuard guard = RenderStateGuard.begin(backend)) {
                // Simulate RenderItem.renderItemModelIntoGUI -> renderItem -> MalisisRenderer throwing mid-vertex
                backend.pushMatrix();
                atlas.setBlurMipmap(false, false);
                backend.pushMatrix();
                backend.pushMatrix();
                backend.brightnessX = 0.0F;
                backend.brightnessY = 0.0F;

                buffer.setTranslation(42.0D, -17.0D, 5.0D);
                buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.ITEM);
                buffer.pos(1.0D, 2.0D, 3.0D)
                    .color(255, 255, 255, 255)
                    .tex(0.0D, 0.0D)
                    .normal(0.0F, 1.0F, 0.0F)
                    .endVertex();
                // Interrupt mid-vertex before endVertex()
                buffer.pos(4.0D, 5.0D, 6.0D);

                throw new ReportedException(CrashReport.makeCrashReport(
                    new NullPointerException("getClientPlayer() is null"), "Rendering item"
                ));
            } catch (ReportedException ignored) {
                // Expected exception caught by ModListScreen
            }
        }).doesNotThrowAnyException();

        assertThat(buffer.isDrawing).isFalse();
        assertThat(buffer.getVertexCount()).isZero();
        assertThat(backend.modelviewDepth).isEqualTo(1);
        assertThat(backend.projectionDepth).isEqualTo(1);
        assertThat(backend.textureDepth).isEqualTo(1);
        assertThat(backend.matrixMode).isEqualTo(GL11.GL_MODELVIEW);
        assertThat(backend.defaultActiveTextureRestored).isTrue();
        assertThat(backend.blockAtlasBound).isTrue();
        assertThat(backend.guiPipelineStateRestored).isTrue();
        assertThat(backend.brightnessX).isEqualTo(240.0F);
        assertThat(backend.brightnessY).isEqualTo(200.0F);
        assertThat(atlas.blur).isFalse();
        assertThat(atlas.mipmap).isTrue();
        assertThat(atlas.blurLast).isFalse();
        assertThat(atlas.mipmapLast).isFalse();

        // Subsequent GUI quad draw must succeed without "Already building!" and with translation reset to (0, 0, 0)
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION);
        buffer.pos(10.0D, 20.0D, 30.0D).endVertex();
        buffer.pos(11.0D, 20.0D, 30.0D).endVertex();
        buffer.pos(11.0D, 21.0D, 30.0D).endVertex();
        buffer.pos(10.0D, 21.0D, 30.0D).endVertex();
        buffer.finishDrawing();

        assertThat(buffer.isDrawing).isFalse();
        assertThat(buffer.getVertexCount()).isEqualTo(4);
        ByteBuffer raw = buffer.getByteBuffer();
        assertThat(raw.getFloat(0)).isEqualTo(10.0F);
        assertThat(raw.getFloat(4)).isEqualTo(20.0F);
        assertThat(raw.getFloat(8)).isEqualTo(30.0F);
        buffer.reset();
    }

    @Test
    void doesNotThrowWhenFailureOccursBeforeBufferBeginOrSetBlurMipmap() {
        BufferBuilder buffer = new BufferBuilder(256);
        TestAtlas atlas = new TestAtlas(false, true, false, false);
        FakeBackend backend = new FakeBackend(buffer, atlas, GL11.GL_MODELVIEW, 1, 1, 1, 240.0F, 240.0F);

        assertThatCode(() -> {
            try (RenderStateGuard guard = RenderStateGuard.begin(backend)) {
                // Simulate failure in getItemModelWithOverrides before begin() or setBlurMipmap()
                throw new IllegalStateException("override failed");
            } catch (IllegalStateException ignored) {
                // Expected exception
            }
        }).doesNotThrowAnyException();

        assertThat(buffer.isDrawing).isFalse();
        assertThat(backend.modelviewDepth).isEqualTo(1);
        assertThat(backend.projectionDepth).isEqualTo(1);
        assertThat(backend.textureDepth).isEqualTo(1);
        // Must preserve original mipmap=true instead of blindly restoring stale mipmapLast=false
        assertThat(atlas.blur).isFalse();
        assertThat(atlas.mipmap).isTrue();
        assertThat(atlas.blurLast).isFalse();
        assertThat(atlas.mipmapLast).isFalse();

        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION);
        buffer.pos(0.0D, 0.0D, 0.0D).endVertex();
        buffer.finishDrawing();
        buffer.reset();
    }

    @Test
    void unwindsTextureAndProjectionStacksAndRestoresMatrixMode() {
        BufferBuilder buffer = new BufferBuilder(256);
        TestAtlas atlas = new TestAtlas(false, true, true, false);
        FakeBackend backend = new FakeBackend(buffer, atlas, GL11.GL_MODELVIEW, 3, 2, 1, 120.0F, 180.0F);

        try (RenderStateGuard guard = RenderStateGuard.begin(backend)) {
            // Simulate renderItemModelIntoGUI + renderItem + renderEffect switching to GL_TEXTURE and pushing
            backend.pushMatrix();
            backend.pushMatrix();
            atlas.setBlurMipmap(false, false);
            // Simulate a mod overwriting blurLast/mipmapLast with a nested call before throwing
            atlas.setBlurMipmap(true, false);

            backend.matrixMode(GL11.GL_PROJECTION);
            backend.pushMatrix();
            backend.matrixMode(GL11.GL_TEXTURE);
            backend.pushMatrix();

            buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.ITEM);
            throw new RuntimeException("glint failed");
        } catch (RuntimeException ignored) {
            // Expected exception
        }

        assertThat(buffer.isDrawing).isFalse();
        assertThat(backend.modelviewDepth).isEqualTo(3);
        assertThat(backend.projectionDepth).isEqualTo(2);
        assertThat(backend.textureDepth).isEqualTo(1);
        assertThat(backend.matrixMode).isEqualTo(GL11.GL_MODELVIEW);
        // Restores true pre-call atlas state even after nested setBlurMipmap calls
        assertThat(atlas.blur).isFalse();
        assertThat(atlas.mipmap).isTrue();
        assertThat(atlas.blurLast).isTrue();
        assertThat(atlas.mipmapLast).isFalse();
        assertThat(backend.events).containsSubsequence("restoreDefaultActiveTexture", "bindBlockAtlas");
    }

    @Test
    void repeatedFailuresDoNotLeakMatrixStackSlots() {
        BufferBuilder buffer = new BufferBuilder(256);
        TestAtlas atlas = new TestAtlas(false, true, false, true);
        FakeBackend backend = new FakeBackend(buffer, atlas, GL11.GL_MODELVIEW, 1, 1, 1, 240.0F, 240.0F);

        // Exceed OpenGL's 32-slot GL_MODELVIEW limit if any push leaked
        for (int i = 0; i < 50; i++) {
            try (RenderStateGuard guard = RenderStateGuard.begin(backend)) {
                backend.pushMatrix();
                backend.pushMatrix();
                atlas.setBlurMipmap(false, false);
                buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.ITEM);
                throw new RuntimeException("icon " + i + " failed");
            } catch (RuntimeException ignored) {
                // Expected exception
            }

            assertThat(backend.modelviewDepth).isEqualTo(1);
            assertThat(buffer.isDrawing).isFalse();
            assertThat(atlas.mipmap).isTrue();
        }
    }

    @Test
    void recoversWhenBeginThrowsWithNullVertexFormat() {
        BufferBuilder buffer = new BufferBuilder(256);
        TestAtlas atlas = new TestAtlas(false, true, false, false);
        FakeBackend backend = new FakeBackend(buffer, atlas, GL11.GL_MODELVIEW, 1, 1, 1, 240.0F, 240.0F);

        assertThatCode(() -> {
            try (RenderStateGuard guard = RenderStateGuard.begin(backend)) {
                buffer.begin(GL11.GL_QUADS, null);
                guard.complete();
            } catch (NullPointerException ignored) {
                // Expected exception thrown inside BufferBuilder#begin after setting isDrawing = true
            }
        }).doesNotThrowAnyException();

        assertThat(buffer.isDrawing).isFalse();
        assertThat(backend.modelviewDepth).isEqualTo(1);

        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION);
        buffer.pos(1.0D, 2.0D, 3.0D).endVertex();
        buffer.finishDrawing();
        buffer.reset();
    }

    @Test
    void normalCompletionPopsGuardMatrixWithoutRunningRecovery() {
        BufferBuilder buffer = new BufferBuilder(256);
        TestAtlas atlas = new TestAtlas(false, true, false, true);
        FakeBackend backend = new FakeBackend(buffer, atlas, GL11.GL_MODELVIEW, 2, 1, 1, 240.0F, 240.0F);

        try (RenderStateGuard guard = RenderStateGuard.begin(backend)) {
            assertThat(backend.modelviewDepth).isEqualTo(3);
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION);
            buffer.pos(1.0D, 2.0D, 3.0D).endVertex();
            buffer.finishDrawing();
            buffer.reset();
            guard.complete();
        }

        assertThat(backend.modelviewDepth).isEqualTo(2);
        assertThat(backend.matrixMode).isEqualTo(GL11.GL_MODELVIEW);
        assertThat(backend.guiPipelineStateRestored).isFalse();
        assertThat(backend.blockAtlasBound).isFalse();
        assertThat(atlas.directRestoreCount).isZero();
    }

    private static final class TestAtlas extends AbstractTexture {

        private int directRestoreCount;

        private TestAtlas(boolean blur, boolean mipmap, boolean blurLast, boolean mipmapLast) {
            this.blur = blur;
            this.mipmap = mipmap;
            this.blurLast = blurLast;
            this.mipmapLast = mipmapLast;
        }

        @Override
        public void setBlurMipmapDirect(boolean blurIn, boolean mipmapIn) {
            this.blur = blurIn;
            this.mipmap = mipmapIn;
            this.directRestoreCount++;
        }

        @Override
        public void loadTexture(IResourceManager resourceManager) { }

    }

    private static final class FakeBackend implements RenderStateGuard.Backend {

        private final BufferBuilder buffer;
        private final TestAtlas atlas;
        private final List<String> events = new ArrayList<>();

        private int matrixMode;
        private int modelviewDepth;
        private int projectionDepth;
        private int textureDepth;
        private float brightnessX;
        private float brightnessY;
        private boolean defaultActiveTextureRestored;
        private boolean blockAtlasBound;
        private boolean guiPipelineStateRestored;

        private FakeBackend(
            BufferBuilder buffer, TestAtlas atlas, int matrixMode, int modelviewDepth, int projectionDepth,
            int textureDepth, float brightnessX, float brightnessY) {
            this.buffer = buffer;
            this.atlas = atlas;
            this.matrixMode = matrixMode;
            this.modelviewDepth = modelviewDepth;
            this.projectionDepth = projectionDepth;
            this.textureDepth = textureDepth;
            this.brightnessX = brightnessX;
            this.brightnessY = brightnessY;
        }

        @Override
        public int getMatrixMode() {
            return this.matrixMode;
        }

        @Override
        public int getMatrixStackDepth(int depthQuery) {
            return switch (depthQuery) {
                case GL11.GL_MODELVIEW_STACK_DEPTH -> this.modelviewDepth;
                case GL11.GL_PROJECTION_STACK_DEPTH -> this.projectionDepth;
                case GL11.GL_TEXTURE_STACK_DEPTH -> this.textureDepth;
                default -> throw new IllegalArgumentException("Unexpected query: " + depthQuery);
            };
        }

        @Override
        public void matrixMode(int mode) {
            this.matrixMode = mode;
        }

        @Override
        public void pushMatrix() {
            switch (this.matrixMode) {
                case GL11.GL_MODELVIEW -> this.modelviewDepth++;
                case GL11.GL_PROJECTION -> this.projectionDepth++;
                case GL11.GL_TEXTURE -> this.textureDepth++;
                default -> throw new IllegalStateException("Unexpected matrix mode: " + this.matrixMode);
            }
        }

        @Override
        public void popMatrix() {
            switch (this.matrixMode) {
                case GL11.GL_MODELVIEW -> {
                    if (this.modelviewDepth <= 1) {
                        throw new IllegalStateException("GL_MODELVIEW stack underflow");
                    }
                    this.modelviewDepth--;
                }
                case GL11.GL_PROJECTION -> {
                    if (this.projectionDepth <= 1) {
                        throw new IllegalStateException("GL_PROJECTION stack underflow");
                    }
                    this.projectionDepth--;
                }
                case GL11.GL_TEXTURE -> {
                    if (this.textureDepth <= 1) {
                        throw new IllegalStateException("GL_TEXTURE stack underflow");
                    }
                    this.textureDepth--;
                }
                default -> throw new IllegalStateException("Unexpected matrix mode: " + this.matrixMode);
            }
        }

        @Override
        public BufferBuilder getBufferBuilder() {
            return this.buffer;
        }

        @Override
        public AbstractTexture getBlockAtlas() {
            return this.atlas;
        }

        @Override
        public void restoreDefaultActiveTexture() {
            this.defaultActiveTextureRestored = true;
            this.events.add("restoreDefaultActiveTexture");
        }

        @Override
        public void bindBlockAtlas() {
            this.blockAtlasBound = true;
            this.events.add("bindBlockAtlas");
        }

        @Override
        public float getLastBrightnessX() {
            return this.brightnessX;
        }

        @Override
        public float getLastBrightnessY() {
            return this.brightnessY;
        }

        @Override
        public void restoreLightmapCoords(float x, float y) {
            this.brightnessX = x;
            this.brightnessY = y;
        }

        @Override
        public void restoreGuiPipelineState() {
            this.guiPipelineStateRestored = true;
        }

    }

}
