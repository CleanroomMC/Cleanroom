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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.platformutils.Platform;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * On Wayland with PRIME render offload, NVIDIA's driver rejects the first eglSwapBuffers with EGL_BAD_DISPLAY once
 * Threaded Optimizations are on, even though the EGLDisplay is valid. The driver reads the knob while it initializes
 * the EGL display inside SDL_CreateWindow, so it has to be in the environment before any window exists. The
 * optimization is off by default, but the driver's application profile turns it on for anything that loads
 * liblwjgl*.so before EGL is initialized, which is why this is needed here at all.
 * <p>
 * Boot calls {@link #apply} before it opens the game's window for the splash, and the game calls it when it opens the
 * window itself.
 * <p>
 * Only runs on Wayland with PRIME offload, a loaded NVIDIA kernel module, and drivers below 600. An unreadable driver
 * version keeps the workaround. The cutoff is a heuristic: 570.x-595.x are affected, 620.x was reportedly unaffected.
 * <p>
 * Opt out with {@code -Dcleanroom.sdl.nvidiaWaylandWorkaround=false}.
 */
public final class NvidiaWayland {

    private static final Path SYS_VERSION_FILE = Path.of("/sys/module/nvidia/version");
    private static final Path PROC_VERSION_FILE = Path.of("/proc/driver/nvidia/version");
    private static final Pattern SYS_VERSION_PATTERN = Pattern.compile("^(\\d{1,4}\\.\\d+(?:\\.\\d+)*)");
    private static final Pattern PROC_VERSION_PATTERN = Pattern.compile(
            "^NVRM version:.*?\\s(\\d{1,4}\\.\\d+(?:\\.\\d+)*)", Pattern.MULTILINE);
    private static final String UNKNOWN_VERSION = "unknown";
    private static final int WORKAROUND_MAX_MAJOR_EXCLUSIVE = 600;

    private static boolean checked;

    private NvidiaWayland() { }

    /**
     * @param videoDriver what {@code SDL_GetCurrentVideoDriver} returns once video is up
     */
    public static synchronized void apply(String videoDriver) {
        if (checked || !"wayland".equals(videoDriver)) {
            return;
        }
        checked = true;
        if (!Boolean.parseBoolean(System.getProperty("cleanroom.sdl.nvidiaWaylandWorkaround", "true"))) {
            return;
        }
        if (!Platform.current().isLinux()) {
            return;
        }
        if (!offloadRequested()) {
            return;
        }
        String driver = driverVersion();
        if (driver == null) {
            return;
        }
        if (!UNKNOWN_VERSION.equals(driver)
                && Integer.parseInt(driver.substring(0, driver.indexOf('.'))) >= WORKAROUND_MAX_MAJOR_EXCLUSIVE) {
            return;
        }
        String threaded = System.getenv("__GL_THREADED_OPTIMIZATIONS");
        if (threaded != null && ("0".equals(threaded.trim()) || threaded.isBlank())) {
            return;
        }
        if (!setenv("__GL_THREADED_OPTIMIZATIONS", "0")) {
            CleanroomLog.sdl3().warn("Could not set __GL_THREADED_OPTIMIZATIONS, so the Wayland swap may keep failing");
            return;
        }
        if (threaded != null) {
            CleanroomLog.sdl3()
                    .warn("Overriding __GL_THREADED_OPTIMIZATIONS={} because it breaks EGL on Wayland "
                                    + "with PRIME offload (driver {}); set "
                                    + "-Dcleanroom.sdl.nvidiaWaylandWorkaround=false to keep it",
                            threaded, driver);
        } else {
            CleanroomLog.sdl3()
                    .info("Disabled NVIDIA Threaded Optimizations for the SDL Wayland window (driver {})", driver);
        }
    }

    private static @Nullable String driverVersion() {
        String version = readVersion(SYS_VERSION_FILE, SYS_VERSION_PATTERN);
        if (version == null) {
            version = readVersion(PROC_VERSION_FILE, PROC_VERSION_PATTERN);
        }
        if (version == null && (Files.exists(SYS_VERSION_FILE) || Files.exists(PROC_VERSION_FILE))) {
            return UNKNOWN_VERSION;
        }
        return version;
    }

    private static @Nullable String readVersion(Path file, Pattern pattern) {
        try {
            Matcher matcher = pattern.matcher(Files.readString(file));
            return matcher.find() ? matcher.group(1) : null;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean offloadRequested() {
        String offload = System.getenv("__NV_PRIME_RENDER_OFFLOAD");
        if (offload != null && !offload.isBlank() && !"0".equals(offload.trim())) {
            return true;
        }
        String vendor = System.getenv("__GLX_VENDOR_LIBRARY_NAME");
        return vendor != null && "nvidia".equalsIgnoreCase(vendor.trim());
    }

    /**
     * {@code libc}'s {@code setenv}, since {@link System#getenv} is a read-only snapshot and the driver reads the process
     * environment.
     */
    private static boolean setenv(String name, String value) {
        Linker linker = Linker.nativeLinker();
        MethodHandle setenv = linker.defaultLookup()
                .find("setenv")
                .map(address -> linker.downcallHandle(address, FunctionDescriptor.of(ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)))
                .orElse(null);
        if (setenv == null) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            return (int) setenv.invokeExact(arena.allocateFrom(name), arena.allocateFrom(value), 1) == 0;
        } catch (Throwable failure) {
            CleanroomLog.sdl3().debug("setenv({}) failed", name, failure);
            return false;
        }
    }

}
