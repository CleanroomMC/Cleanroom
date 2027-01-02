/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl;

import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDL_MainThreadCallback;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.macosx.ObjCRuntime;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;

/**
 * Draws taskbar progress over the Dock icon, since SDL shows none on macOS.
 * <p>
 * AppKit only runs on the main thread, so updates queue there through SDL and only the latest one is drawn. The bar is
 * drawn into the icon itself, because AppKit's own views take structs by value, which LWJGL cannot pass.
 */
final class DockProgress {

    private static final long MSG_SEND = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");
    private static final String ICON = "/assets/cleanroom/icon.png";
    private static final AtomicBoolean queued = new AtomicBoolean();
    private static final SDL_MainThreadCallback APPLY = SDL_MainThreadCallback.create(_ -> apply());

    private static volatile Window.Progress state = Window.Progress.NONE;
    private static volatile float value;
    // Only the main thread touches these
    private static @Nullable BufferedImage icon;
    private static boolean replaced;
    private static long original;
    private static Window.Progress shownState = Window.Progress.NONE;
    private static int shownPercent = -1;

    private DockProgress() { }

    static void set(Window.Progress state, float value) {
        DockProgress.state = state;
        DockProgress.value = value;
        if (queued.compareAndSet(false, true) && !SDLInit.SDL_RunOnMainThread(APPLY, 0L, false)) {
            queued.set(false);
            SDL.tryCheck(false, "SDL_RunOnMainThread");
        }
    }

    private static void apply() {
        queued.set(false);
        Window.Progress state = DockProgress.state;
        boolean bar = state == Window.Progress.NORMAL
                || state == Window.Progress.PAUSED
                || state == Window.Progress.ERROR;
        int percent = bar ? Math.round(Math.clamp(value, 0F, 1F) * 100) : -1;
        if (state == shownState && percent == shownPercent) {
            return;
        }
        shownState = state;
        shownPercent = percent;

        long app = send(ObjCRuntime.objc_getClass("NSApplication"), "sharedApplication");
        if (!bar) {
            if (replaced) {
                replaced = false;
                JNI.invokePPPV(app, ObjCRuntime.sel_getUid("setApplicationIconImage:"), original, MSG_SEND);
                release(original);
            }
            return;
        }

        byte[] png = draw(state, percent);
        if (png == null) {
            return;
        }
        if (!replaced) {
            replaced = true;
            original = send(send(app, "applicationIconImage"), "retain");
        }
        ByteBuffer bytes = MemoryUtil.memAlloc(png.length).put(png).flip();
        try {
            long data = JNI.invokePPPPP(send(ObjCRuntime.objc_getClass("NSData"), "alloc"),
                    ObjCRuntime.sel_getUid("initWithBytes:length:"), MemoryUtil.memAddress(bytes), png.length,
                    MSG_SEND);
            long image = JNI.invokePPPP(send(ObjCRuntime.objc_getClass("NSImage"), "alloc"),
                    ObjCRuntime.sel_getUid("initWithData:"), data, MSG_SEND);
            release(data);
            if (image != 0L) {
                JNI.invokePPPV(app, ObjCRuntime.sel_getUid("setApplicationIconImage:"), image, MSG_SEND);
                release(image);
            }
        } finally {
            MemoryUtil.memFree(bytes);
        }
    }

    private static byte @Nullable [] draw(Window.Progress state, int percent) {
        try {
            if (icon == null) {
                try (InputStream input = DockProgress.class.getResourceAsStream(ICON)) {
                    if (input == null) {
                        return null;
                    }
                    icon = ImageIO.read(input);
                }
            }
            int width = icon.getWidth();
            int height = icon.getHeight();
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, width, height, icon.getRGB(0, 0, width, height, null, 0, width), 0, width);

            int fill = switch (state) {
                case PAUSED -> 0xFFE0A030;
                case ERROR -> 0xFFD9443A;
                default -> 0xFF2A6AA8;
            };
            float left = width * 0.1F;
            float right = width * 0.9F;
            float radius = height * 0.045F;
            float centerY = height * 0.88F;
            float edge = left + (right - left) * percent / 100F;
            for (int y = (int) (centerY - radius); y <= (int) (centerY + radius); y++) {
                for (int x = (int) left; x <= (int) right; x++) {
                    // A capsule, so the ends round off
                    float nearestX = Math.clamp(x + 0.5F, left + radius, right - radius);
                    float dx = x + 0.5F - nearestX;
                    float dy = y + 0.5F - centerY;
                    if (dx * dx + dy * dy <= radius * radius) {
                        image.setRGB(x, y, x + 0.5F < edge ? fill : 0xE0202630);
                    }
                }
            }

            ByteArrayOutputStream png = new ByteArrayOutputStream();
            ImageIO.write(image, "png", png);
            return png.toByteArray();
        } catch (IOException e) {
            CleanroomLog.sdl3().debug("Could not draw the Dock progress", e);
            return null;
        }
    }

    private static long send(long receiver, String selector) {
        return JNI.invokePPP(receiver, ObjCRuntime.sel_getUid(selector), MSG_SEND);
    }

    private static void release(long object) {
        JNI.invokePPV(object, ObjCRuntime.sel_getUid("release"), MSG_SEND);
    }

}
