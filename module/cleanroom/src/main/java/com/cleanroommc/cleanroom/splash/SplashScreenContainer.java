/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.splash;

import com.cleanroommc.cleanroom.boot.splash.GameWindow;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.sun.management.OperatingSystemMXBean;
import org.jspecify.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Owns the renderer, the SDL splash in the game's window or a Swing process. Boot's {@link Splash} defines this class
 * on a loader of its own and drives it from the main thread, before the game loader exists.
 */
public final class SplashScreenContainer {

    static final Duration THREAD_STOP_TIMEOUT = Duration.ofSeconds(10);
    static final long FRAME_NANOS = TimeUnit.SECONDS.toNanos(1) / 30;
    private static final long USAGE_SAMPLE_NANOS = TimeUnit.MILLISECONDS.toNanos(500);

    private final Thread gameThread = Thread.currentThread();
    private final Thread usageThread;

    private volatile boolean running = true;
    private LaunchProgress.@Nullable State published;
    private @Nullable SplashState shown;
    private volatile SplashState.Usage usage = SplashState.Usage.UNKNOWN;

    private SplashScreenContainer() {
        usageThread = new Thread(this::sampleUsage, "cleanroom-splash-usage-0");
        usageThread.setDaemon(true);
        usageThread.start();
    }

    /**
     * Draws into {@code window} on the calling thread, or falls back to the Swing helper on a thread of its own.
     *
     * @param window the game's window with its context current, or null when boot could not open it
     */
    public static Splash.Renderer start(Path gameDirectory, Path assetsDirectory, @Nullable String assetIndex,
            @Nullable GameWindow window) {
        CleanroomLog.splash().info("Starting splash screen.");
        SplashScreenContainer screen = new SplashScreenContainer();
        if (window != null) {
            try {
                return new SdlSplashScreen(screen, window, gameDirectory, assetsDirectory, assetIndex);
            } catch (Throwable failure) {
                CleanroomLog.splash().warn("SDL splash unavailable. Falling back to Swing.", failure);
            }
        }
        return new SwingSplashScreen(screen, Splash.rememberedWindow(gameDirectory.resolve("config")));
    }

    boolean isRunning() {
        return running && gameThread.isAlive();
    }

    void stop() {
        running = false;
        LockSupport.unpark(usageThread);
        CleanroomLog.splash().info("Splash screen stopped.");
    }

    /**
     * Only the thread that draws calls this.
     */
    SplashState nextFrame() {
        LaunchProgress.State state = LaunchProgress.state();
        SplashState.Usage usage = this.usage;
        if (state != published || shown == null || shown.usage() != usage) {
            published = state;
            shown = new SplashState("Cleanroom", state.message(), state.detail(), state.secondary(), state.progress(),
                    state.stage().compareTo(LaunchProgress.Stage.MINECRAFT) >= 0, state.taskbar(), usage);
        }
        return shown;
    }

    /**
     * Samples away from the renderer, since the CPU bean takes about 20 ms to come up.
     */
    private void sampleUsage() {
        OperatingSystemMXBean os;
        try {
            os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        } catch (LinkageError missing) {
            // A runtime linked without jdk.management
            os = null;
        }
        Runtime runtime = Runtime.getRuntime();
        long lastCpuTime = os == null ? -1 : os.getProcessCpuTime();
        long lastTime = System.nanoTime();
        while (isRunning()) {
            LockSupport.parkNanos(USAGE_SAMPLE_NANOS);

            // The bean's own load counts every core of the machine, past what the game may use
            long cpuTime = os == null ? -1 : os.getProcessCpuTime();
            long time = System.nanoTime();
            float cpu = cpuTime < 0 || lastCpuTime < 0
                    ? -1
                    : Math.min(1,
                            (cpuTime - lastCpuTime) / (float) ((time - lastTime) * runtime.availableProcessors()));
            lastCpuTime = cpuTime;
            lastTime = time;

            long committed = runtime.totalMemory();
            usage = new SplashState.Usage(committed - runtime.freeMemory(), committed, runtime.maxMemory(), cpu);
        }
    }

}
