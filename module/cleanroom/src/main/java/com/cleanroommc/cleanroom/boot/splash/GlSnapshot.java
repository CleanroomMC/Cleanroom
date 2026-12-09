/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.splash;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

/**
 * The GL state the splash and Minecraft's {@code GlStateManager} rely on, read from the current context. The splash
 * puts it back after it draws. While Minecraft loads, the main thread moves between the window's context and a
 * shared one, and carries it across so {@code GlStateManager}'s cache matches whichever context is current.
 */
public final class GlSnapshot {

    /**
     * {@code GlStateManager} tracks this many texture units.
     */
    private static final int UNITS = 8;
    private static final int[] CAPABILITIES = {
            GL11.GL_BLEND, GL11.GL_DEPTH_TEST, GL11.GL_CULL_FACE, GL11.GL_SCISSOR_TEST, GL11.GL_STENCIL_TEST,
            GL11.GL_POLYGON_OFFSET_FILL, GL11.GL_POLYGON_OFFSET_LINE, GL11.GL_COLOR_LOGIC_OP
    };
    private static final int[] FIXED_CAPABILITIES = {
            GL11.GL_ALPHA_TEST, GL11.GL_LIGHTING, GL11.GL_LIGHT0, GL11.GL_LIGHT1, GL11.GL_LIGHT2, GL11.GL_LIGHT3,
            GL11.GL_LIGHT4, GL11.GL_LIGHT5, GL11.GL_LIGHT6, GL11.GL_LIGHT7, GL11.GL_COLOR_MATERIAL, GL11.GL_FOG,
            GL11.GL_NORMALIZE, GL12.GL_RESCALE_NORMAL, GL11.GL_TEXTURE_GEN_S, GL11.GL_TEXTURE_GEN_T,
            GL11.GL_TEXTURE_GEN_R, GL11.GL_TEXTURE_GEN_Q
    };
    private static final int[] MATRICES = { GL11.GL_PROJECTION, GL11.GL_MODELVIEW, GL11.GL_TEXTURE };
    private static final int[] MATRIX_BINDINGS = {
            GL11.GL_PROJECTION_MATRIX, GL11.GL_MODELVIEW_MATRIX, GL11.GL_TEXTURE_MATRIX
    };

    private final GLCapabilities capabilities = GL.getCapabilities();
    private final boolean fixed;
    private final boolean[] enabled = new boolean[CAPABILITIES.length];
    private final boolean[] fixedEnabled = new boolean[FIXED_CAPABILITIES.length];
    private final int[] blend = new int[4];
    private final boolean[] colorMask = new boolean[4];
    private final int[] viewport = new int[4];
    private final float[] clearColor = new float[4];
    private final float[] color = new float[4];
    private final boolean depthMask;
    private final int depthFunc;
    private final double clearDepth;
    private final int cullFace;
    private final float polygonOffsetFactor;
    private final float polygonOffsetUnits;
    private final int logicOp;
    private final int alphaFunc;
    private final float alphaRef;
    private final int colorMaterialFace;
    private final int colorMaterialMode;
    private final int fogMode;
    private final float fogDensity;
    private final float fogStart;
    private final float fogEnd;
    private final int shadeModel;
    private final int matrixMode;
    private final float[][] matrices = new float[MATRICES.length][16];
    private final int program;
    private final int arrayBuffer;
    private final int uniformBuffer;
    private final int storageBuffer;
    private final int indirectBuffer;
    private final int vertexArray;
    private final int drawFramebuffer;
    private final int readFramebuffer;
    private final int activeTexture;
    private final boolean[] texture2DEnabled = new boolean[UNITS];
    private final int[] texture2D = new int[UNITS];
    private final int[] texture2DArray = new int[UNITS];

    private GlSnapshot() {
        fixed = !capabilities.OpenGL32
                || (GL11.glGetInteger(GL32.GL_CONTEXT_PROFILE_MASK) & GL32.GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;
        for (int i = 0; i < CAPABILITIES.length; i++) {
            enabled[i] = GL11.glIsEnabled(CAPABILITIES[i]);
        }
        blend[0] = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        blend[1] = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        blend[2] = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        blend[3] = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer flags = stack.malloc(4);
            GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, flags);
            for (int i = 0; i < 4; i++) {
                colorMask[i] = flags.get(i) != 0;
            }
            GL11.glGetBooleanv(GL11.GL_DEPTH_WRITEMASK, flags);
            depthMask = flags.get(0) != 0;
        }
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        GL11.glGetFloatv(GL11.GL_COLOR_CLEAR_VALUE, clearColor);
        depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        clearDepth = GL11.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE);
        cullFace = GL11.glGetInteger(GL11.GL_CULL_FACE_MODE);
        polygonOffsetFactor = GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_FACTOR);
        polygonOffsetUnits = GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_UNITS);
        logicOp = GL11.glGetInteger(GL11.GL_LOGIC_OP_MODE);
        program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        arrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        uniformBuffer = capabilities.OpenGL31 ? GL11.glGetInteger(GL31.GL_UNIFORM_BUFFER_BINDING) : 0;
        storageBuffer = capabilities.OpenGL43 ? GL11.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING) : 0;
        indirectBuffer = capabilities.OpenGL40 ? GL11.glGetInteger(GL40.GL_DRAW_INDIRECT_BUFFER_BINDING) : 0;
        vertexArray = capabilities.OpenGL30 ? GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING) : 0;
        drawFramebuffer = capabilities.OpenGL30 ? GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) : 0;
        readFramebuffer = capabilities.OpenGL30 ? GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING) : 0;
        activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        for (int unit = 0; unit < UNITS; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            texture2DEnabled[unit] = fixed && GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
            texture2D[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            texture2DArray[unit] = capabilities.OpenGL30 ? GL11.glGetInteger(GL30.GL_TEXTURE_BINDING_2D_ARRAY) : 0;
        }
        GL13.glActiveTexture(activeTexture);

        if (fixed) {
            for (int i = 0; i < FIXED_CAPABILITIES.length; i++) {
                fixedEnabled[i] = GL11.glIsEnabled(FIXED_CAPABILITIES[i]);
            }
            GL11.glGetFloatv(GL11.GL_CURRENT_COLOR, color);
            alphaFunc = GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC);
            alphaRef = GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF);
            colorMaterialFace = GL11.glGetInteger(GL11.GL_COLOR_MATERIAL_FACE);
            colorMaterialMode = GL11.glGetInteger(GL11.GL_COLOR_MATERIAL_PARAMETER);
            fogMode = GL11.glGetInteger(GL11.GL_FOG_MODE);
            fogDensity = GL11.glGetFloat(GL11.GL_FOG_DENSITY);
            fogStart = GL11.glGetFloat(GL11.GL_FOG_START);
            fogEnd = GL11.glGetFloat(GL11.GL_FOG_END);
            shadeModel = GL11.glGetInteger(GL11.GL_SHADE_MODEL);
            matrixMode = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
            for (int i = 0; i < MATRICES.length; i++) {
                GL11.glGetFloatv(MATRIX_BINDINGS[i], matrices[i]);
            }
        } else {
            alphaFunc = 0;
            alphaRef = 0;
            colorMaterialFace = 0;
            colorMaterialMode = 0;
            fogMode = 0;
            fogDensity = 0;
            fogStart = 0;
            fogEnd = 0;
            shadeModel = 0;
            matrixMode = 0;
        }
    }

    public static GlSnapshot capture() {
        return new GlSnapshot();
    }

    private static void toggle(int capability, boolean on) {
        if (on) {
            GL11.glEnable(capability);
        } else {
            GL11.glDisable(capability);
        }
    }

    /**
     * Puts the state back in the context it was read from.
     */
    public void restore() {
        apply(true);
    }

    /**
     * Applies the state to another context that shares objects with the one it was read from. Vertex arrays and
     * framebuffers aren't shared, so the current context keeps its own bindings.
     */
    public void transfer() {
        apply(false);
    }

    private void apply(boolean sameContext) {
        for (int i = 0; i < CAPABILITIES.length; i++) {
            toggle(CAPABILITIES[i], enabled[i]);
        }
        GL14.glBlendFuncSeparate(blend[0], blend[1], blend[2], blend[3]);
        GL11.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        GL11.glDepthMask(depthMask);
        GL11.glDepthFunc(depthFunc);
        GL11.glClearDepth(clearDepth);
        GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        GL11.glClearColor(clearColor[0], clearColor[1], clearColor[2], clearColor[3]);
        GL11.glCullFace(cullFace);
        GL11.glPolygonOffset(polygonOffsetFactor, polygonOffsetUnits);
        GL11.glLogicOp(logicOp);
        GL20.glUseProgram(program);
        if (sameContext && capabilities.OpenGL30) {
            GL30.glBindVertexArray(vertexArray);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arrayBuffer);
        if (capabilities.OpenGL31) {
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uniformBuffer);
        }
        if (capabilities.OpenGL43) {
            GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, storageBuffer);
        }
        if (capabilities.OpenGL40) {
            GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, indirectBuffer);
        }
        for (int unit = 0; unit < UNITS; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            if (fixed) {
                toggle(GL11.GL_TEXTURE_2D, texture2DEnabled[unit]);
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture2D[unit]);
            if (capabilities.OpenGL30) {
                GL11.glBindTexture(GL30.GL_TEXTURE_2D_ARRAY, texture2DArray[unit]);
            }
        }
        GL13.glActiveTexture(activeTexture);

        if (fixed) {
            for (int i = 0; i < FIXED_CAPABILITIES.length; i++) {
                toggle(FIXED_CAPABILITIES[i], fixedEnabled[i]);
            }
            GL11.glColor4f(color[0], color[1], color[2], color[3]);
            GL11.glAlphaFunc(alphaFunc, alphaRef);
            GL11.glColorMaterial(colorMaterialFace, colorMaterialMode);
            GL11.glFogi(GL11.GL_FOG_MODE, fogMode);
            GL11.glFogf(GL11.GL_FOG_DENSITY, fogDensity);
            GL11.glFogf(GL11.GL_FOG_START, fogStart);
            GL11.glFogf(GL11.GL_FOG_END, fogEnd);
            GL11.glShadeModel(shadeModel);
            for (int i = 0; i < MATRICES.length; i++) {
                GL11.glMatrixMode(MATRICES[i]);
                GL11.glLoadMatrixf(matrices[i]);
            }
            GL11.glMatrixMode(matrixMode);
        }
    }

}
