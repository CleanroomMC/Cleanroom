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

import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLMain;
import org.lwjgl.sdl.SDLPlatform;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Point;
import org.lwjgl.system.MemoryStack;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

/**
 * The game's window and GL context. Boot opens them for the splash, and the game's {@code Window} takes them over.
 * Both share the GL setup here, so the context is the one the game would have made itself.
 *
 * @param window  the SDL window
 * @param context the GL context, current on the main thread
 */
public record GameWindow(long window, long context) {

    public static final String TITLE = "Cleanroom";
    public static final int DEPTH_BITS = 24;
    public static final int STENCIL_BITS = 8;

    private static final int[] VERSIONS = { 46, 45, 44, 43, 42, 41, 40, 33, 32, 31, 30, 21 };

    /**
     * The framebuffer attributes, set before the window opens.
     */
    public static void attributes(int depthBits, int stencilBits, boolean debug) {
        SDLVideo.SDL_GL_ResetAttributes();
        check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DOUBLEBUFFER, 1), "SDL_GL_DOUBLEBUFFER");
        check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DEPTH_SIZE, depthBits), "SDL_GL_DEPTH_SIZE");
        check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_STENCIL_SIZE, stencilBits), "SDL_GL_STENCIL_SIZE");
        if (debug) {
            check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_FLAGS, SDLVideo.SDL_GL_CONTEXT_DEBUG_FLAG),
                    "SDL_GL_CONTEXT_FLAGS");
        }
    }

    /**
     * Tries each desktop GL version from {@code major.minor} down, then 2.1.
     *
     * @return the context, or 0 when no desktop version works
     */
    public static long createContext(long window, int major, int minor, boolean core) {
        int requested = major * 10 + minor;
        for (int version : VERSIONS) {
            if (version > requested && version != 21) {
                continue;
            }
            // Mesa grants a 3.1 request as core when the driver lacks GL_ARB_compatibility
            if (version == 31 && !core) {
                continue;
            }
            check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, version / 10), "GL major");
            check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, version % 10), "GL minor");
            check(SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK,
                            version < 32
                                    ? 0
                                    : core
                                            ? SDLVideo.SDL_GL_CONTEXT_PROFILE_CORE
                                            : SDLVideo.SDL_GL_CONTEXT_PROFILE_COMPATIBILITY),
                    "GL profile");
            long context = SDLVideo.SDL_GL_CreateContext(window);
            if (context != 0L) {
                return context;
            }
        }
        return 0L;
    }

    /**
     * Opens the window hidden, on the main thread, with the size the launcher asked for and the GL setup in the
     * client config.
     *
     * @param remembered the center of the window as it last closed, or null
     * @throws IllegalStateException when SDL can't open a window or GL context
     */
    static GameWindow open(LaunchContext launch, int @Nullable [] remembered) {
        Config config = Config.read(launch.gameDir().resolve("config/cleanroom/client.cfg"));
        check(SDLInit.SDL_SetAppMetadata(TITLE, null, "com.cleanroommc.cleanroom"), "SDL_SetAppMetadata");
        check(SDLInit.SDL_SetAppMetadataProperty(SDLInit.SDL_PROP_APP_METADATA_TYPE_STRING, "game"),
                "SDL_SetAppMetadataProperty");
        if ("Android".equals(SDLPlatform.SDL_GetPlatform())) {
            SDLMain.SDL_SetMainReady();
        }
        check(SDLInit.SDL_InitSubSystem(SDLInit.SDL_INIT_VIDEO | SDLInit.SDL_INIT_EVENTS), "SDL_InitSubSystem");
        String driver = SDLVideo.SDL_GetCurrentVideoDriver();
        if (driver != null) {
            NvidiaWayland.apply(driver);
        }

        attributes(DEPTH_BITS, STENCIL_BITS, config.debug);
        long flags = SDLVideo.SDL_WINDOW_OPENGL | SDLVideo.SDL_WINDOW_HIGH_PIXEL_DENSITY | SDLVideo.SDL_WINDOW_RESIZABLE
                | SDLVideo.SDL_WINDOW_HIDDEN;
        if (config.maximized) {
            flags |= SDLVideo.SDL_WINDOW_MAXIMIZED;
        }
        long window = SDLVideo.SDL_CreateWindow(TITLE, size(launch, "width", 854), size(launch, "height", 480), flags);
        if (window == 0L) {
            throw new IllegalStateException("SDL_CreateWindow: " + SDLError.SDL_GetError());
        }
        // Wayland does not place windows
        if (remembered != null && !"wayland".equals(driver)) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int display = SDLVideo.SDL_GetDisplayForPoint(SDL_Point.malloc(stack)
                                .set(remembered[0], remembered[1]));
                if (display != 0) {
                    int centered = SDLVideo.SDL_WINDOWPOS_CENTERED_DISPLAY(display);
                    SDLVideo.SDL_SetWindowPosition(window, centered, centered);
                }
            }
        }
        long context = createContext(window, config.major, config.minor, !config.compatibility);
        if (context == 0L || !SDLVideo.SDL_GL_MakeCurrent(window, context)) {
            String error = SDLError.SDL_GetError();
            if (context != 0L) {
                SDLVideo.SDL_GL_DestroyContext(context);
            }
            SDLVideo.SDL_DestroyWindow(window);
            throw new IllegalStateException("No GL context for the game's window: " + error);
        }
        return new GameWindow(window, context);
    }

    private static int size(LaunchContext launch, String name, int fallback) {
        try {
            return Math.max(1, Integer.parseInt(launch.arguments().value(name, Integer.toString(fallback))));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static void check(boolean success, String call) {
        if (!success) {
            throw new IllegalStateException(call + ": " + SDLError.SDL_GetError());
        }
    }

    /**
     * The keys of {@code ClientConfig} that shape the window. Forge's config isn't up this early, so this reads its file,
     * and the defaults match {@code ClientConfig}'s.
     */
    private static final class Config {

        int major = 4;
        int minor = 6;
        boolean compatibility = true;
        boolean debug;
        boolean maximized;

        static Config read(Path file) {
            Config config = new Config();
            try (BufferedReader reader = Files.newBufferedReader(file)) {
                int depth = 0;
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.strip();
                    if (line.endsWith("{")) {
                        depth++;
                    } else if (line.equals("}")) {
                        depth--;
                    } else if (depth == 1 && line.length() > 2 && line.charAt(1) == ':') {
                        int equals = line.indexOf('=');
                        if (equals > 0) {
                            config.set(line.substring(2, equals), line.substring(equals + 1));
                        }
                    }
                }
            } catch (NoSuchFileException e) {
                return config;
            } catch (IOException | RuntimeException e) {
                CleanroomLog.splash().warn("Could not read the window's settings from {}", file, e);
            }
            return config;
        }

        private void set(String key, String value) {
            switch (key) {
                case "openGlVersionMajor" -> major = Integer.parseInt(value);
                case "openGlVersionMinor" -> minor = Integer.parseInt(value);
                case "openGlCompatProfile" -> compatibility = Boolean.parseBoolean(value);
                case "openGlDebugContext" -> debug = Boolean.parseBoolean(value);
                case "windowStartMaximized" -> maximized = Boolean.parseBoolean(value);
                default -> { }
            }
        }

    }

}
