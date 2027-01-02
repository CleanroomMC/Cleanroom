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

import com.cleanroommc.cleanroom.boot.splash.NvidiaWayland;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.client.sdl.audio.AudioDevices;
import com.cleanroommc.cleanroom.client.sdl.audio.AudioInternal;
import com.cleanroommc.cleanroom.client.sdl.camera.CameraInternal;
import com.cleanroommc.cleanroom.client.sdl.camera.Cameras;
import com.cleanroommc.cleanroom.client.sdl.hid.Hid;
import com.cleanroommc.cleanroom.client.sdl.hid.HidInternal;
import com.cleanroommc.cleanroom.client.sdl.input.Gamepads;
import com.cleanroommc.cleanroom.client.sdl.input.Haptics;
import com.cleanroommc.cleanroom.client.sdl.input.InputInternal;
import com.cleanroommc.cleanroom.client.sdl.input.Joysticks;
import com.cleanroommc.cleanroom.client.sdl.input.Keyboard;
import com.cleanroommc.cleanroom.client.sdl.input.Mouse;
import com.cleanroommc.cleanroom.client.sdl.input.Pens;
import com.cleanroommc.cleanroom.client.sdl.input.Sensors;
import com.cleanroommc.cleanroom.client.sdl.input.Touches;
import com.cleanroommc.cleanroom.client.sdl.input.virtual.Text;
import com.cleanroommc.cleanroom.client.sdl.video.Displays;
import com.cleanroommc.cleanroom.client.sdl.video.VideoInternal;
import com.cleanroommc.cleanroom.event.EventScope;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.platformutils.Platform;

import net.minecraft.launchwrapper.Launch;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLHints;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLLog;
import org.lwjgl.sdl.SDLMain;
import org.lwjgl.sdl.SDLPlatform;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_LogOutputFunction;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.linux.DynamicLinkLoader;

import java.awt.image.BufferedImage;

/**
 * The way into SDL. Every device, subsystem and lifecycle call is exposed through here.
 */
public final class SDL {

    /**
     * Every {@code com.cleanroommc.cleanroom.client.sdl.events} event is posted here, not in the global scope.
     */
    private static final EventScope EVENTS = Events.scope();

    private static int initializedBits;
    private static SDL_LogOutputFunction logOutput;

    private SDL() { }

    public static EventScope events() {
        return EVENTS;
    }

    public static Window window() {
        return Window.main();
    }

    public static Window.Builder createWindow() {
        return Window.builder();
    }

    public static Displays displays() {
        return VideoInternal.displays();
    }

    public static Keyboard keyboard() {
        return InputInternal.keyboard();
    }

    public static Mouse mouse() {
        return InputInternal.mouse();
    }

    public static Text text() {
        Window window = Window.main();
        return window == null ? null : window.text();
    }

    public static Gamepads gamepads() {
        return InputInternal.gamepads();
    }

    public static Joysticks joysticks() {
        return InputInternal.joysticks();
    }

    public static Haptics haptics() {
        return InputInternal.haptics();
    }

    public static Sensors sensors() {
        return InputInternal.sensors();
    }

    public static Touches touches() {
        return InputInternal.touches();
    }

    public static Pens pens() {
        return InputInternal.pens();
    }

    public static Cameras cameras() {
        return CameraInternal.cameras();
    }

    public static AudioDevices audio() {
        return AudioInternal.audio();
    }

    public static Hid hid() {
        return HidInternal.hid();
    }

    public static Clipboard clipboard() {
        return Clipboard.INSTANCE;
    }

    public static FileDialogs dialogs() {
        return FileDialogs.INSTANCE;
    }

    public static Desktop desktop() {
        return Desktop.INSTANCE;
    }

    public static FileSystem files() {
        return FileSystem.INSTANCE;
    }

    public static RuntimeInfo runtime() {
        return RuntimeInfo.INSTANCE;
    }

    public static Power power() {
        return Power.query();
    }

    public static SystemTheme theme() {
        return SystemTheme.current();
    }

    public static Tray createTray(BufferedImage icon, String tooltip) {
        return Tray.create(icon, tooltip);
    }

    /**
     * Closes the splash once Minecraft has loaded. The main window shows unless the player closed the splash.
     */
    public static void closeSplash() {
        Splash.close();
        Window window = Window.main();
        if (window != null && window.hidden() != Splash.closeRequested()) {
            if (window.hidden()) {
                window.show();
            } else {
                window.hide();
            }
        }
    }

    /**
     * Brings up the video and event subsystems, if they are not already up.
     */
    public static void ensureVideo() {
        ensureSubsystem(SDLInit.SDL_INIT_VIDEO | SDLInit.SDL_INIT_EVENTS);
    }

    /**
     * Initializes whichever SDL {@code flags} is passed through the argument.
     *
     * <p>SDL delivers nothing for a subsystem that was never initialized.
     *
     * @param flags one or more {@code SDL_INIT_*} bits
     */
    public static synchronized void ensureSubsystem(int flags) {
        int missing = flags & ~initializedBits;
        if (missing == 0) {
            return;
        }
        installLog();
        prepare(missing);
        check(SDLInit.SDL_InitSubSystem(missing), "SDL_InitSubSystem");
        initializedBits |= missing;
        if ((missing & SDLInit.SDL_INIT_VIDEO) != 0) {
            NvidiaWayland.apply(SDLVideo.SDL_GetCurrentVideoDriver());
        }
    }

    /**
     * Sets an SDL hint. Some hints are ignored once the matching subsystem is up.
     */
    public static void hint(String name, String value) {
        if (name == null || value == null) {
            throw new IllegalArgumentException("Hint name and value cannot be null");
        }
        check(SDLHints.SDL_SetHint(name, value), "SDL_SetHint(" + name + ")");
    }

    /**
     * @param flags one or more {@code SDL_INIT_*} bits
     * @return whether every one of them is up
     */
    public static synchronized boolean isInitialized(int flags) {
        return (initializedBits & flags) == flags;
    }

    public static synchronized void shutdown() {
        Lifecycle.reset();
        CleanroomWindowBridge.uninstall();
        rememberMainWindow();
        Window.closeMain();
        if (initializedBits == 0) {
            return;
        }
        boolean wayland = "wayland".equals(SDLVideo.SDL_GetCurrentVideoDriver());
        SDLInit.SDL_Quit();
        initializedBits = 0;
        if (wayland && Platform.current().isLinux()) {
            skipNativeExitHandlers();
        }
    }

    /**
     * @param result the {@code boolean} an SDL call returned
     * @param call the call's name, for the message
     * @throws SDLException if the call failed
     */
    public static void check(boolean result, String call) {
        if (!result) {
            throw new SDLException(call + " failed: " + SDLError.SDL_GetError());
        }
    }

    /**
     * Logs a failed optional SDL call at {@code debug} rather than throwing {@link SDLException}.
     *
     * @param result the {@code boolean} an SDL call returned
     * @param call the call's name, for the message
     * @return {@code result}
     */
    public static boolean tryCheck(boolean result, String call) {
        if (!result) {
            CleanroomLog.sdl3().debug("{} failed: {}", call, SDLError.SDL_GetError());
        }
        return result;
    }

    /**
     * @param handle a pointer an SDL call returned
     * @param call the call's name, for the message
     * @return {@code handle}
     * @throws SDLException if the call returned null
     */
    public static long checkHandle(long handle, String call) {
        if (handle == 0L) {
            throw new SDLException(call + " failed: " + SDLError.SDL_GetError());
        }
        return handle;
    }

    /**
     * SDL_InitSubSystem refuses to run on Android until SDL_SetMainReady() has been called.
     */
    static boolean isAndroid() {
        return "Android".equals(SDLPlatform.SDL_GetPlatform());
    }

    /**
     * Wayland does not place windows, and a minimized window sits off every display.
     */
    private static void rememberMainWindow() {
        Window main = Window.main();
        if (main == null
                || Launch.minecraftHome == null
                || main.minimized()
                || "wayland".equals(SDLVideo.SDL_GetCurrentVideoDriver())) {
            return;
        }
        int[] position = main.position();
        Splash.rememberWindow(CleanroomEnvironment.configDirectory(), position[0] + main.width() / 2,
                position[1] + main.height() / 2);
    }

    /**
     * Hints that must be set before a subsystem comes up, plus app metadata for the video path.
     */
    private static void prepare(int missing) {
        if (isAndroid()) {
            SDLMain.SDL_SetMainReady();
        }
        if ((missing & SDLInit.SDL_INIT_VIDEO) != 0) {
            Text.implementIME(true, true);
            check(SDLInit.SDL_SetAppMetadata("Cleanroom", System.getProperty("cleanroom.version"),
                            "com.cleanroommc.cleanroom"),
                    "SDL_SetAppMetadata");
            check(SDLInit.SDL_SetAppMetadataProperty(SDLInit.SDL_PROP_APP_METADATA_TYPE_STRING, "game"),
                    "SDL_SetAppMetadataProperty");
        }
    }

    /*
     * JVM calls exit() off the main thread. With two or more EGL contexts created, NVIDIA's EGL atexit
     * teardown races its worker threads and segfaults. Registered last, _exit runs first and ends the
     * process with the JVM's status once shutdown hooks are done.
     * `on_exit` is glibc only.
     */
    private static void skipNativeExitHandlers() {
        long self = DynamicLinkLoader.dlopen((CharSequence) null, DynamicLinkLoader.RTLD_LAZY);
        long onExit = DynamicLinkLoader.dlsym(self, "on_exit");
        long exit = DynamicLinkLoader.dlsym(self, "_exit");
        if (onExit != 0L && exit != 0L) {
            JNI.invokePPI(exit, 0L, onExit);
        }
    }

    private static void installLog() {
        if (logOutput != null) {
            return;
        }
        logOutput = SDL_LogOutputFunction.create((_, category, priority, message) -> {
            String text = MemoryUtil.memUTF8(message);
            if (priority >= SDLLog.SDL_LOG_PRIORITY_ERROR) {
                CleanroomLog.sdl3().error("[{}] {}", category, text);
            } else if (priority == SDLLog.SDL_LOG_PRIORITY_WARN) {
                CleanroomLog.sdl3().warn("[{}] {}", category, text);
            } else if (priority == SDLLog.SDL_LOG_PRIORITY_INFO) {
                CleanroomLog.sdl3().info("[{}] {}", category, text);
            } else {
                CleanroomLog.sdl3().debug("[{}] {}", category, text);
            }
        });
        SDLLog.SDL_SetLogOutputFunction(logOutput, 0L);
    }

}
