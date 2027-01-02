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

import static com.cleanroommc.cleanroom.splash.renderer.SplashFade.easeInOut;
import static com.cleanroommc.cleanroom.splash.renderer.SplashFade.millis;

/**
 * The intro and then the status screen, on one timeline for every {@link GlSplashRenderer}. Text comes before rects
 * where nothing overlaps, so each kind makes one batch.
 */
final class SplashScene<F> {

    private static final String ENGLISH_CHARACTERS = " !\"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_`abcdefghijklmnopqrstuvwxyz{|}~";
    private static final long LOGO_MILLIS = 1200;
    private static final long ICON_MILLIS = 480;
    private static final long TITLE_IN_MILLIS = 200;
    private static final long TITLE_CHAR_TYPE_MILLIS = 40;
    private static final long TITLE_CHAR_FADE_IN_MILLIS = 180;
    private static final long TITLE_HOLD_MILLIS = 650;
    private static final long WARMING_BAR_CYCLE_MILLIS = 1400;
    private static final long WARMING_BAR_FADE_OUT_MILLIS = 200;
    private static final long STATUS_FADE_IN_MILLIS = 150;
    private static final long LOADING_BAR_CYCLE_MILLIS = 1600;
    private static final float ICON_SIZE = 120;
    private static final float METER_MARGIN = 32;
    private static final float METER_WIDTH = 200;
    private static final float METER_TEXT_Y = 18;
    private static final float METER_TEXT_SIZE = 16;
    private static final float METER_BAR_Y = 42;
    private static final float METER_BAR_HEIGHT = 4;
    // Usage sampled every 500ms
    private static final float METER_EASE = 0.25F;
    private static final long MEGABYTE = 1024 * 1024;

    private final GlSplashRenderer<F, ?> renderer;

    private Stage stage = Stage.LOGO;
    private long start = -1;
    private long titleStart;
    private long holdStart;
    private long barFadeStart = -1;
    private long iconStart = -1;
    private SplashFade fade = new SplashFade(SplashFade.OUT_MILLIS);
    private boolean fontLoadingAtEntry;
    private String title = "";
    private @Nullable F titleFont;
    private float memoryUsedShown;
    private float memoryCommittedShown;
    private float cpuShown;

    SplashScene(GlSplashRenderer<F, ?> renderer) {
        this.renderer = renderer;
    }

    void draw(SplashState state) {
        long now = millis();
        if (start < 0) {
            start = now;
        }
        if (stage == Stage.LOGO && now - start >= LOGO_MILLIS) {
            fontLoadingAtEntry = !renderer.fontLoader.isFinished();
            renderer.loadFont();
            title = fontLoadingAtEntry ? "Warming Up" : "Cleanroom";
            titleFont = renderer.font;
            renderer.warmUp(titleFont, title);
            now = millis();
            titleStart = now;
            stage = Stage.TITLE_FADE_IN;
        }
        // Rest of the intro would hide the status until the splash closes
        if (state.booted() && stage != Stage.LOGO) {
            stage = Stage.FINISHED;
        }

        if (stage == Stage.FINISHED) {
            status(state, now);
        } else {
            intro(state, now);
        }
    }

    private void intro(SplashState state, long now) {
        SplashPalette palette = renderer.palette;
        renderer.logo(Math.min(1F, (now - start) / (float) LOGO_MILLIS));
        centered(state.message(), SplashLayout.HEIGHT * 0.88F, 20, palette.detail());
        F titleFont = this.titleFont;
        if (stage == Stage.LOGO || titleFont == null) {
            return;
        }

        long titleTime = now - titleStart;
        long fadeIn = fontLoadingAtEntry
                ? TITLE_IN_MILLIS
                : TITLE_CHAR_FADE_IN_MILLIS + (title.length() - 1) * TITLE_CHAR_TYPE_MILLIS;
        float progress = stage == Stage.TITLE_FADE_IN ? easeInOut(titleTime / (float) fadeIn) : 1;
        float size = titleFont == renderer.fallback ? 30 : 40;
        float x = 4 + (SplashLayout.WIDTH - renderer.width(titleFont, title, size)) / 2F;
        float y = SplashLayout.HEIGHT * 0.74F;
        if (stage == Stage.TITLE_FADE_IN && !fontLoadingAtEntry) {
            for (int i = 0; i < title.length(); i++) {
                String character = title.substring(i, i + 1);
                float shown = easeInOut((titleTime - i * TITLE_CHAR_TYPE_MILLIS) / (float) TITLE_CHAR_FADE_IN_MILLIS);
                renderer.text(titleFont, character, x, y, size, SplashPalette.alpha(palette.title(), shown));
                x += renderer.width(titleFont, character, size);
            }
        } else {
            renderer.text(titleFont, title, x, y, size, SplashPalette.alpha(palette.title(), progress));
        }

        if (stage == Stage.TITLE_HOLD && now - holdStart >= TITLE_HOLD_MILLIS) {
            stage = Stage.FADE_OUT;
        }
        if (stage == Stage.FONT_LOADING && renderer.fontLoader.isFinished()) {
            stage = Stage.BAR_FADE_OUT;
            barFadeStart = now;
        }

        float barFadeOut = barFadeStart < 0 ? 0 : easeInOut((now - barFadeStart) / (float) WARMING_BAR_FADE_OUT_MILLIS);
        if (fontLoadingAtEntry && stage != Stage.FADE_OUT) {
            float opacity = progress * (1F - barFadeOut);
            sweep(SplashLayout.HEIGHT * 0.83F, 180, 5, 50, titleTime, WARMING_BAR_CYCLE_MILLIS, SplashPalette.alpha(
                            palette.title(), opacity * 40 / 255F),
                    SplashPalette.alpha(palette.message(), opacity));
        }

        if (stage == Stage.FADE_OUT) {
            float fadeOut = fade.step(now);
            renderer.cover(fadeOut);
            if (fadeOut >= 1) {
                stage = Stage.FINISHED;
            }
        } else if (stage == Stage.TITLE_FADE_IN && progress >= 1) {
            holdStart = now;
            if (fontLoadingAtEntry) {
                stage = Stage.FONT_LOADING;
            } else {
                stage = Stage.TITLE_HOLD;
                renderer.warmUp(renderer.font, ENGLISH_CHARACTERS);
            }
        } else if (stage == Stage.BAR_FADE_OUT && barFadeOut >= 1) {
            renderer.loadFont();
            renderer.warmUp(renderer.font, ENGLISH_CHARACTERS);
            stage = Stage.FADE_OUT;
        }
    }

    private void status(SplashState state, long now) {
        SplashPalette palette = renderer.palette;
        renderer.loadFont();
        if (iconStart < 0) {
            iconStart = now;
            fade = new SplashFade(STATUS_FADE_IN_MILLIS);
        }
        long iconTime = now - iconStart;
        renderer.icon((SplashLayout.WIDTH - ICON_SIZE) / 2F, SplashLayout.HEIGHT * 0.15F, ICON_SIZE, Math.min(1F,
                        iconTime / (float) ICON_MILLIS),
                iconTime / 1000F);

        centered(state.title(), 200, 40, palette.title());
        centered(state.message(), 240, 25, palette.message());
        centered(state.details(), 292, 25, palette.detail());
        centered(state.secondary(), 322, 20, palette.faint());

        SplashState.Usage usage = state.usage();
        boolean cpu = usage.cpu() >= 0;
        float cpuX = SplashLayout.WIDTH - METER_MARGIN - METER_WIDTH;
        meterText(METER_MARGIN, "Memory", usage.memoryUsed() / MEGABYTE + " / " + usage.memoryMax() / MEGABYTE + " MB");
        if (cpu) {
            meterText(cpuX, "CPU", Math.round(usage.cpu() * 100) + "%");
        }

        if (state.progress() >= 0) {
            float barX = (SplashLayout.WIDTH - 300) / 2F;
            bar(barX, 273, 300, 7, palette.track());
            bar(barX, 273, 300 * state.progress(), 7, palette.accent());
        } else {
            sweep(273, 300, 7, 80, now - start, LOADING_BAR_CYCLE_MILLIS, palette.track(), palette.accent());
        }

        float memoryMax = Math.max(1, usage.memoryMax());
        float memoryRatio = usage.memoryUsed() / memoryMax;
        memoryUsedShown += (memoryRatio - memoryUsedShown) * METER_EASE;
        memoryCommittedShown += (usage.memoryCommitted() / memoryMax - memoryCommittedShown) * METER_EASE;
        cpuShown += (Math.max(0, usage.cpu()) - cpuShown) * METER_EASE;
        meterBar(METER_MARGIN, 1, palette.track());
        meterBar(METER_MARGIN, memoryCommittedShown, palette.committed());
        meterBar(METER_MARGIN, memoryUsedShown, palette.memory(memoryRatio));
        if (cpu) {
            meterBar(cpuX, 1, palette.track());
            meterBar(cpuX, cpuShown, palette.accent());
        }

        if (!fade.done()) {
            renderer.cover(1F - fade.step(now));
        }
    }

    private void centered(String text, float y, float size, int color) {
        if (!text.isEmpty()) {
            renderer.text(text, (SplashLayout.WIDTH - renderer.width(text, size)) / 2F, y, size, color);
        }
    }

    private void meterText(float x, String label, String value) {
        renderer.text(label, x, METER_TEXT_Y, METER_TEXT_SIZE, renderer.palette.faint());
        renderer.text(value, x + METER_WIDTH - renderer.width(value, METER_TEXT_SIZE), METER_TEXT_Y, METER_TEXT_SIZE,
                renderer.palette.detail());
    }

    private void meterBar(float x, float filled, int color) {
        bar(x, METER_BAR_Y, METER_WIDTH * filled, METER_BAR_HEIGHT, color);
    }

    /**
     * A bar with round ends, never narrower than they are.
     */
    private void bar(float x, float y, float width, float height, int color) {
        renderer.rect(x, y, Math.max(height, width), height, height / 2F, color);
    }

    /**
     * A centered bar with a segment that moves back and forth, for work without a count.
     */
    private void sweep(float y, float width, float height, float segment, long time, long cycle, int track, int color) {
        float x = (SplashLayout.WIDTH - width) / 2F;
        float position = easeInOut(1F - Math.abs(time % cycle / (float) cycle * 2F - 1F));
        bar(x, y, width, height, track);
        bar(x + position * (width - segment), y, segment, height, color);
    }

    private enum Stage {

        LOGO,
        TITLE_FADE_IN,
        TITLE_HOLD,
        FONT_LOADING,
        BAR_FADE_OUT,
        FADE_OUT,
        FINISHED

    }

}
