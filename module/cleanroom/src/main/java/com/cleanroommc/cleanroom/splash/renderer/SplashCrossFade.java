/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.splash.renderer;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL20;

/**
 * The splash's last frame, which fades out over another loading screen. It draws with the fixed pipeline, so it needs a
 * compatibility profile. Each call needs a context that shares the texture.
 */
public final class SplashCrossFade implements AutoCloseable {

    private final int texture = GlSplashRenderer.texture(GL11.GL_NEAREST, GL12.GL_CLAMP_TO_EDGE);
    private final SplashFade fade = new SplashFade(SplashFade.OUT_MILLIS);

    /**
     * Takes the frame in the back buffer.
     */
    public SplashCrossFade(int width, int height) {
        GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB, 0, 0, width, height, 0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
    }

    /**
     * Draws over the whole window, with blending on and everything else off. Leaves its own matrices and texture.
     *
     * @return whether the fade goes on
     */
    public boolean draw(int width, int height) {
        float opacity = 1 - fade.step(SplashFade.millis());
        GL20.glUseProgram(0);
        GL11.glViewport(0, 0, width, height);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
        GL11.glColor4f(1, 1, 1, opacity);
        GL11.glBegin(GL11.GL_TRIANGLE_STRIP);
        for (int corner = 0; corner < 4; corner++) {
            int x = corner & 1;
            int y = corner >> 1;
            GL11.glTexCoord2f(x, y);
            GL11.glVertex2f(x * 2 - 1, y * 2 - 1);
        }
        GL11.glEnd();
        return !fade.done();
    }

    @Override
    public void close() {
        GL11.glDeleteTextures(texture);
    }

}
