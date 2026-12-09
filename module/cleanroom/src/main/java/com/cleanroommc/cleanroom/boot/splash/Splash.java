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
import com.cleanroommc.cleanroom.boot.bedrock.ScanReport;
import com.cleanroommc.cleanroom.boot.crash.Crashes;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress.Stage;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Sneaky.ThrowingSupplier;

import org.jspecify.annotations.Nullable;

import org.lwjgl.sdl.SDLVideo;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The screen from boot until the main menu. Boot code and then Minecraft's loading publish what they are doing to
 * {@link LaunchProgress}, and a renderer on a loader of its own draws the latest state into the game's window.
 * <p>
 * Every call does nothing on the server, and when the splash is off or could not start.
 */
public final class Splash {

    private static final String ENABLED = "cleanroom.splash";
    private static final String CONTAINER = "com.cleanroommc.cleanroom.splash.SplashScreenContainer";
    private static final String WINDOW_FILE = "cleanroom_window.properties";
    private static final long FRAME_NANOS = TimeUnit.SECONDS.toNanos(1) / 30;
    private static final ThreadFactory BOOT_THREADS = Thread.ofPlatform().name("cleanroom-boot-", 0).factory();

    private static volatile boolean started;
    private static volatile @Nullable Renderer renderer;
    private static volatile boolean closeRequested;
    private static @Nullable URLClassLoader loader;
    private static @Nullable LaunchContext launch;
    private static List<Path> classpath = List.of();
    private static @Nullable GameWindow window;
    private static boolean adopted;

    private Splash() { }

    /**
     * Opens the game's window on the main thread, before any boot work. Turned off by {@code cleanroom.splash=false}.
     */
    public static void start(LaunchContext launch, List<Path> classpath) {
        if (!launch.client() || !Boolean.parseBoolean(System.getProperty(ENABLED, "true"))) {
            return;
        }
        Splash.launch = launch;
        Splash.classpath = classpath;
        try {
            window = GameWindow.open(launch, rememberedWindow(launch.gameDir().resolve("config")));
        } catch (RuntimeException | LinkageError e) {
            CleanroomLog.splash().warn("Could not open the game's window for the splash", e);
        }
        started = true;
    }

    /**
     * Runs {@code boot} on a worker and draws the splash on this thread, the main one, until it returns. The splash then
     * draws on a thread of its own until {@link #takeWindow}. A {@link ScanReport} shows until the player restarts, which
     * runs {@code boot} again, or quits, which throws it. Any other failure writes a crash report, which shows until the
     * player quits. A crash a digester reframes shows as problems, which the player can restart from until the game
     * loader exists.
     */
    public static <T> T run(ThrowingSupplier<T> boot, boolean client) throws Throwable {
        if (!started) {
            try {
                return boot.get();
            } catch (ScanReport report) {
                throw report;
            } catch (Throwable failure) {
                Crashes.boot(failure, LaunchProgress.state().message(), client);
                throw failure;
            }
        }
        CompletableFuture<T> task = worker(boot);
        open();
        while (true) {
            try {
                Renderer renderer = Splash.renderer;
                while (renderer != null) {
                    long frameStart = System.nanoTime();
                    if (!draw(renderer::frame)) {
                        break;
                    }
                    try {
                        return finish(task, FRAME_NANOS - (System.nanoTime() - frameStart));
                    } catch (TimeoutException e) {
                        // The next frame is due
                    }
                }
                return finish(task, Long.MAX_VALUE);
            } catch (ScanReport report) {
                if (!restart(report.problems(), true)) {
                    close();
                    throw report;
                }
                task = worker(boot);
            } catch (Throwable failure) {
                Stage stage = LaunchProgress.state().stage();
                Crashes.Report report = Crashes.boot(failure, LaunchProgress.state().message(), client);
                List<String> problems = report.digest().problems();
                if (problems.isEmpty()) {
                    crash(LaunchProgress.state().message(), report.text(), report.file());
                } else if (restart(problems, stage.ordinal() < Stage.LOADER.ordinal())) {
                    task = worker(boot);
                    continue;
                }
                close();
                throw failure;
            }
        }
    }

    /**
     * Shows problems that stop Minecraft's loading until the player quits. Boot can't run again by then, so there is no
     * Restart.
     *
     * @return whether the splash showed them
     */
    public static boolean report(List<String> problems) {
        return show(renderer -> renderer.report(problems, false));
    }

    /**
     * Shows a crash until the player quits, while the splash draws.
     *
     * @param description what the game was doing
     * @param report      the crash report, or the stack trace when there is none
     * @param file        where the report is saved, or null
     * @return whether the splash showed it, or the player had closed the splash
     */
    public static boolean crash(String description, String report, @Nullable Path file) {
        return show(renderer -> renderer.crash(description, report, file));
    }

    /**
     * The game's window and its context, for the game to keep and make current. The splash stops drawing until
     * {@link #resume}. Null when boot didn't open one.
     */
    public static synchronized @Nullable GameWindow takeWindow() {
        pause();
        GameWindow window = Splash.window;
        adopted = window != null;
        return window;
    }

    /**
     * Whether the splash is up, so a window the game opens itself stays hidden until the splash closes.
     */
    public static boolean showing() {
        return renderer != null;
    }

    /**
     * Whether the splash draws in the game's window, so the game hands it the window's context while Minecraft loads.
     */
    public static boolean inWindow() {
        Renderer renderer = Splash.renderer;
        return renderer != null && renderer.inWindow();
    }

    /**
     * Hands the window's context to the splash, once the calling thread has released it.
     */
    public static void resume() {
        Renderer renderer = Splash.renderer;
        if (renderer != null) {
            renderer.resume();
        }
    }

    /**
     * Takes the window's context back from the splash, and returns once it is free to make current.
     */
    public static void pause() {
        Renderer renderer = Splash.renderer;
        if (renderer != null) {
            renderer.pause();
        }
    }

    /**
     * Fades the splash out over {@code screen}, which then draws in its place until Minecraft has loaded. The screen's
     * first frame must be ready to draw at once. A crash or the problems that stop the load still show on the splash.
     *
     * @return whether the splash took the screen, which it then closes. The caller closes one it didn't take
     */
    public static boolean handOver(LoadingScreen screen) {
        Renderer renderer = Splash.renderer;
        return renderer != null && renderer.handOver(screen);
    }

    /**
     * The player closed the splash, so the game exits at its next safe point.
     */
    public static void requestClose() {
        closeRequested = true;
    }

    public static boolean closeRequested() {
        return closeRequested;
    }

    /**
     * Remembers the center of the game window as it closes, so the next splash opens on that display.
     */
    public static void rememberWindow(Path configDirectory, int x, int y) {
        Properties window = new Properties();
        window.setProperty("x", Integer.toString(x));
        window.setProperty("y", Integer.toString(y));
        try (Writer writer = Files.newBufferedWriter(configDirectory.resolve(WINDOW_FILE))) {
            window.store(writer, null);
        } catch (IOException e) {
            CleanroomLog.splash().debug("Could not remember where the game window closed", e);
        }
    }

    /**
     * @return the center of the game window as it last closed, or null when it never closed where it can be placed
     */
    public static int @Nullable [] rememberedWindow(Path configDirectory) {
        Properties window = new Properties();
        try (Reader reader = Files.newBufferedReader(configDirectory.resolve(WINDOW_FILE))) {
            window.load(reader);
            return new int[] { Integer.parseInt(window.getProperty("x")), Integer.parseInt(window.getProperty("y")) };
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException | RuntimeException e) {
            CleanroomLog.splash().debug("Could not read where the game window closed", e);
            return null;
        }
    }

    /**
     * Frees the renderer once Minecraft has loaded. The window and context are the game's by then, and are destroyed
     * here only when it never took them.
     */
    public static void close() {
        Renderer renderer;
        URLClassLoader loader;
        GameWindow window;
        synchronized (Splash.class) {
            renderer = Splash.renderer;
            loader = Splash.loader;
            window = adopted ? null : Splash.window;
            Splash.renderer = null;
            Splash.loader = null;
            Splash.window = null;
        }
        if (renderer != null) {
            renderer.close();
        }
        if (window != null) {
            SDLVideo.SDL_GL_MakeCurrent(window.window(), 0L);
            SDLVideo.SDL_GL_DestroyContext(window.context());
            SDLVideo.SDL_DestroyWindow(window.window());
        }
        if (loader != null) {
            close(loader);
        }
    }

    private static void close(URLClassLoader loader) {
        try {
            loader.close();
        } catch (IOException e) {
            CleanroomLog.splash().warn("Could not close the splash's class loader", e);
        }
    }

    private static boolean show(Consumer<Renderer> screen) {
        Renderer renderer = Splash.renderer;
        if (renderer == null || !renderer.inWindow()) {
            return false;
        }
        try {
            screen.accept(renderer);
            return true;
        } catch (Throwable e) {
            CleanroomLog.splash().warn("The splash could not show the failure", e);
            return false;
        }
    }

    private static <T> CompletableFuture<T> worker(ThrowingSupplier<T> boot) {
        CompletableFuture<T> task = new CompletableFuture<>();
        Thread worker = BOOT_THREADS.newThread(() -> {
            try {
                task.complete(boot.get());
            } catch (Throwable e) {
                task.completeExceptionally(e);
            }
        });
        worker.setContextClassLoader(Thread.currentThread().getContextClassLoader());
        worker.start();
        return task;
    }

    /**
     * @return whether the player restarted, with the state back at the start of boot
     */
    private static boolean restart(List<String> problems, boolean restartable) {
        Renderer renderer = Splash.renderer;
        if (renderer == null) {
            return false;
        }
        try {
            if (!renderer.report(problems, restartable)) {
                return false;
            }
        } catch (Throwable e) {
            CleanroomLog.splash().warn("The splash could not show the scan report", e);
            return false;
        }
        LaunchProgress.restart();
        return true;
    }

    private static <T> T finish(CompletableFuture<T> task, long nanos) throws Throwable {
        T result;
        try {
            result = task.get(Math.max(0, nanos), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            throw e.getCause();
        }
        Renderer renderer = Splash.renderer;
        if (renderer != null) {
            draw(() -> {
                renderer.bootFinished();
                return true;
            });
        }
        return result;
    }

    /**
     * A renderer that fails stops drawing, and boot goes on.
     */
    private static boolean draw(BooleanSupplier frame) {
        try {
            return frame.getAsBoolean();
        } catch (Throwable e) {
            CleanroomLog.splash().warn("The splash stopped drawing", e);
            return false;
        }
    }

    private static void open() {
        LaunchContext launch = Splash.launch;
        if (launch == null) {
            return;
        }
        Path gameDir = launch.gameDir();
        String assets = launch.arguments().value("assetsDir");
        URLClassLoader loader = null;
        try {
            loader = loader(classpath);
            Renderer renderer = (Renderer) MethodHandles.publicLookup()
                    .findStatic(loader.loadClass(CONTAINER), "start", MethodType.methodType(Renderer.class, Path.class,
                                    Path.class, String.class, GameWindow.class))
                    .invoke(gameDir, assets == null ? gameDir.resolve("assets") : Path.of(assets),
                            launch.arguments().value("assetIndex"), window);
            synchronized (Splash.class) {
                Splash.loader = loader;
                Splash.renderer = renderer;
            }
        } catch (Throwable e) {
            CleanroomLog.splash().warn("The splash could not start", e);
            if (loader != null) {
                close(loader);
            }
        }
    }

    /**
     * Kirino and the renderer get a loader apart from the game's. LWJGL comes from the library loader, so the splash
     * and the game share one SDL and one GL.
     */
    private static URLClassLoader loader(List<Path> classpath) throws IOException {
        URL[] urls = new URL[classpath.size()];
        for (int i = 0; i < urls.length; i++) {
            urls[i] = classpath.get(i).toUri().toURL();
        }
        return new URLClassLoader("cleanroom-splash", urls, Splash.class.getClassLoader());
    }

    /**
     * What draws the splash. Boot drives it on the main thread.
     */
    public interface Renderer extends AutoCloseable {

        /**
         * Pumps events and draws one frame.
         *
         * @return false once the splash no longer draws on this thread
         */
        boolean frame();

        /**
         * Shows the problems that stop the launch until the player restarts or quits, and pumps events on the calling
         * thread meanwhile. During boot it draws on the calling thread too. Once Minecraft loads its render thread draws,
         * and the player can only quit.
         *
         * @param restartable whether the player can restart, which only boot can offer
         * @return whether the player restarted
         * @throws IllegalStateException when Minecraft is loading and the splash isn't drawing
         */
        boolean report(List<String> problems, boolean restartable);

        /**
         * Shows a crash until the player quits, drawing on the thread {@link #report} draws on.
         *
         * @throws IllegalStateException when the splash isn't drawing
         */
        void crash(String description, String report, @Nullable Path file);

        /**
         * Puts GL back as the game left it, and goes on drawing as {@link #resume} does when it draws in the game's
         * window.
         */
        void bootFinished();

        /**
         * Whether it draws in the game's window, and so needs the window's context while Minecraft loads.
         */
        boolean inWindow();

        /**
         * Draws on a thread of its own with the window's context, which the calling thread has released.
         */
        void resume();

        /**
         * Stops drawing, and returns once the window's context is released.
         */
        void pause();

        /**
         * Draws {@code screen} in place of the splash once Minecraft loads. Main thread only.
         *
         * @return false when it can't, such as in a core profile, and the caller keeps {@code screen}
         */
        boolean handOver(LoadingScreen screen);

        /**
         * Frees what the renderer holds, on the main thread.
         */
        @Override
        void close();

    }

    /**
     * Another loading screen for the game's window, such as a mod's.
     */
    public interface LoadingScreen {

        /**
         * How long each frame is up, in nanoseconds.
         */
        long frameNanos();

        /**
         * Draws one frame on the splash's render thread, with the window's context current. It may use the fixed
         * pipeline, and the splash puts the GL state back after it. Once it throws, the screen is closed and the splash
         * draws again.
         *
         * @param width  of the window in pixels
         * @param height of the window in pixels
         */
        void frame(int width, int height) throws Throwable;

        /**
         * Frees what the screen holds, with the window's context current. Runs once, on the main thread as the splash
         * closes, or on the render thread after a frame failed.
         */
        void close() throws Throwable;

    }

}
