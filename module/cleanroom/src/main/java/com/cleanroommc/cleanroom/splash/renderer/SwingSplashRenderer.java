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

import com.cleanroommc.cleanroom.splash.SplashState;

import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import javax.swing.JPanel;

public final class SwingSplashRenderer extends JPanel {

    private static final int METER_WIDTH = 200;
    private static final long MEGABYTE = 1024 * 1024;

    private final Runnable startupReady;
    private final SplashPalette palette;

    private @Nullable SplashState state;
    private boolean startupSignaled;

    public SwingSplashRenderer(Runnable startupReady, SplashPalette palette) {
        this.startupReady = startupReady;
        this.palette = palette;
    }

    private static void drawText(Graphics2D draw, String value, float x, float y, float size, int color) {
        draw.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 1).deriveFont(size));
        draw.setColor(new Color(color, true));
        draw.drawString(value, x, y);
    }

    public void update(SplashState state) {
        if (this.state == state) {
            return;
        }

        this.state = state;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        if (state == null) {
            return;
        }

        Graphics2D draw = (Graphics2D) graphics.create();
        try {
            draw.setColor(new Color(palette.background(), true));
            draw.fillRect(0, 0, getWidth(), getHeight());
            SplashLayout.Letterbox view = SplashLayout.Letterbox.of(getWidth(), getHeight());
            draw.translate(view.x(), view.y());
            draw.scale(view.scale(), view.scale());
            draw.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            draw.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            drawText(draw, state.title(), 48, 106, 32, palette.title());
            drawText(draw, state.message(), 48, 190, 16, palette.message());
            drawText(draw, state.details(), 48, 286, 16, palette.detail());
            drawText(draw, state.secondary(), 48, 312, 14, palette.faint());

            SplashState.Usage usage = state.usage();
            float memoryRatio = usage.memoryUsed() / (float) Math.max(1, usage.memoryMax());
            drawMeter(draw, 48, "Memory", usage.memoryUsed() / MEGABYTE + " / " + usage.memoryMax() / MEGABYTE + " MB",
                    usage.memoryCommitted() / (float) Math.max(1, usage.memoryMax()), memoryRatio,
                    palette.memory(memoryRatio));
            if (usage.cpu() >= 0) {
                drawMeter(draw, SplashLayout.WIDTH - 48 - METER_WIDTH, "CPU", Math.round(usage.cpu() * 100) + "%", 0,
                        usage.cpu(), palette.accent());
            }
        } finally {
            draw.dispose();
        }

        if (!startupSignaled) {
            startupSignaled = true;
            startupReady.run();
        }
    }

    private void drawMeter(Graphics2D draw, int x, String label, String value, float behind, float fill, int color) {
        drawText(draw, label, x, 34, 13, palette.faint());
        int width = draw.getFontMetrics().stringWidth(value);
        drawText(draw, value, x + METER_WIDTH - width, 34, 13, palette.detail());
        draw.setColor(new Color(palette.track(), true));
        draw.fillRoundRect(x, 42, METER_WIDTH, 4, 4, 4);
        draw.setColor(new Color(palette.committed(), true));
        draw.fillRoundRect(x, 42, Math.round(METER_WIDTH * behind), 4, 4, 4);
        draw.setColor(new Color(color, true));
        draw.fillRoundRect(x, 42, Math.round(METER_WIDTH * fill), 4, 4, 4);
    }

}
