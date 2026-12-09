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
import com.cleanroommc.cleanroom.boot.splash.GlSnapshot;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.splash.renderer.GlSplashRenderer;
import com.cleanroommc.cleanroom.splash.renderer.RasterSplashRenderer;
import com.cleanroommc.cleanroom.splash.renderer.ReportView;
import com.cleanroommc.cleanroom.splash.renderer.SdlSplashRenderer;
import com.cleanroommc.cleanroom.splash.renderer.SplashCrossFade;
import com.cleanroommc.cleanroom.splash.renderer.SplashImages;
import com.cleanroommc.cleanroom.splash.renderer.SplashLayout;
import com.cleanroommc.cleanroom.splash.renderer.SplashPalette;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.common.base.Preconditions;
import com.google.common.util.concurrent.Uninterruptibles;
import org.jspecify.annotations.Nullable;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLClipboard;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLMisc;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLPixels;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_EventFilter;
import org.lwjgl.sdl.SDL_MouseButtonEvent;
import org.lwjgl.sdl.SDL_MouseWheelEvent;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * The SDL splash, drawn on the main thread into the game's window with the game's context.
 */
final class SdlSplashScreen implements Splash.Renderer {

    private final SplashScreenContainer screen;
    private final long window;
    private final long context;
    private final Path gameDirectory;
    private final Path assetsDirectory;
    private final @Nullable String assetIndex;
    private final GLCapabilities capabilities;
    private final boolean compatibility;
    private final GlSnapshot game;
    private final SDL_EventFilter watch;

    // Only the thread that draws touches these
    private GlSplashRenderer<?, ?> renderer;
    private @Nullable GlSplashRenderer<?, ?> failed;
    private volatile @Nullable ReportView report;
    // The main thread sets it, and the thread that draws clears it once a frame fails
    private volatile Splash.@Nullable LoadingScreen guest;
    private boolean guestShown;
    private @Nullable SplashCrossFade crossFade;
    private boolean shown;
    private boolean stopped;
    private boolean centerPending = System.getenv("NIRI_SOCKET") != null;
    private long centerDeadline;
    private volatile boolean dark;
    private volatile boolean closing;
    // The render thread's hand-off, guarded by this
    private @Nullable Thread thread;
    private boolean drawing;
    private boolean holding;
    private boolean closed;

    SdlSplashScreen(SplashScreenContainer screen, GameWindow window, Path gameDirectory, Path assetsDirectory,
            @Nullable String assetIndex) throws Exception {
        this.screen = screen;
        this.window = window.window();
        this.context = window.context();
        this.gameDirectory = gameDirectory;
        this.assetsDirectory = assetsDirectory;
        this.assetIndex = assetIndex;

        capabilities = GL.createCapabilities();
        CleanroomLog.splash()
                .info("Splash GL context.\nVideo Driver: {}\nGL Vendor: {}\nRenderer: {}\nVersion: {}",
                        SDLVideo.SDL_GetCurrentVideoDriver(), GL11.glGetString(GL11.GL_VENDOR),
                        GL11.glGetString(GL11.GL_RENDERER), GL11.glGetString(GL11.GL_VERSION));
        Preconditions.checkState(capabilities.OpenGL20, "Splash requires OpenGL 2.0.");
        compatibility = !capabilities.OpenGL32
                || (GL11.glGetInteger(GL32.GL_CONTEXT_PROFILE_MASK) & GL32.GL_CONTEXT_COMPATIBILITY_PROFILE_BIT) != 0;

        game = GlSnapshot.capture();
        renderer = capabilities.OpenGL46 && !Boolean.getBoolean("cleanroom.splash.raster") ? shaders() : raster();
        dark = systemDark();
        icon();
        if (!SDLVideo.SDL_GL_SetSwapInterval(0)) {
            CleanroomLog.splash().debug("Could not disable splash VSync: {}", SDLError.SDL_GetError());
        }

        int windowId = SDLVideo.SDL_GetWindowID(this.window);
        watch = SDL_EventFilter.create((_, address) -> {
            // Borrowed
            // Must not close
            SDL_Event event = SDL_Event.create(address);
            if (event.type() == SDLEvents.SDL_EVENT_QUIT
                    || (event.type() == SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED
                            && event.window().windowID() == windowId)) {
                Splash.requestClose();
                closing = true;
            } else if (event.type() == SDLEvents.SDL_EVENT_SYSTEM_THEME_CHANGED) {
                dark = systemDark();
            }
            return true;
        });
        if (!SDLEvents.SDL_AddEventWatch(watch, 0)) {
            String error = SDLError.SDL_GetError();
            watch.free();
            renderer.close();
            throw new IllegalStateException("SDL_AddEventWatch: " + error);
        }
    }

    private static void checkSDL(boolean success, String operation) {
        Preconditions.checkState(success, "%s: %s", operation, SDLError.SDL_GetError());
    }

    /**
     * The splash stays dark unless the system asks for light.
     */
    private static boolean systemDark() {
        return SDLVideo.SDL_GetSystemTheme() != SDLVideo.SDL_SYSTEM_THEME_LIGHT;
    }

    @Override
    public boolean frame() {
        if (stopped) {
            return false;
        }
        SDLEvents.SDL_PumpEvents();
        if (closing) {
            // The game exits at its next safe point, and keeps the window hidden until then
            stopped = true;
            SDLVideo.SDL_HideWindow(window);
            return false;
        }
        if (!shown) {
            checkSDL(SDLVideo.SDL_ShowWindow(window), "SDL_ShowWindow");
            // Boot has no count over its whole length, and LoadingTracker counts once Minecraft loads
            if (!SDLVideo.SDL_SetWindowProgressState(window, SDLVideo.SDL_PROGRESS_STATE_INDETERMINATE)) {
                CleanroomLog.splash().debug("Could not set the splash's taskbar progress: {}", SDLError.SDL_GetError());
            }
            shown = true;
        }
        draw();
        if (centerPending) {
            if (centerDeadline == 0) {
                centerDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            }
            centerPending = System.nanoTime() < centerDeadline
                    && !NiriWindowPlacement.centerWindowOnNiri(GameWindow.TITLE,
                            "x11".equals(SDLVideo.SDL_GetCurrentVideoDriver()) ? null : ProcessHandle.current().pid());
        }
        return true;
    }

    @Override
    public boolean report(List<String> problems, boolean restartable) {
        boolean threaded = threaded();
        if (closing || !threaded && stopped) {
            return false;
        }
        ReportView view = ReportView.problems(problems, restartable && !threaded);
        return show(view, threaded, String.join("\n", problems), gameDirectory.resolve("mods"))
                == ReportView.Action.RESTART;
    }

    @Override
    public void crash(String description, String report, @Nullable Path file) {
        boolean threaded = threaded();
        if (closing) {
            return;
        }
        Preconditions.checkState(threaded || !stopped, "The splash isn't drawing");
        show(ReportView.crash(description, report, file != null), threaded, report, file);
    }

    @Override
    public void bootFinished() {
        if (stopped) {
            return;
        }
        stopped = true;
        game.restore();
        if (inWindow()) {
            checkSDL(SDLVideo.SDL_GL_MakeCurrent(window, 0L), "SDL_GL_MakeCurrent");
            GL.setCapabilities(null);
            resume();
        }
    }

    @Override
    public boolean inWindow() {
        return shown && !closing;
    }

    @Override
    public synchronized void resume() {
        if (closed || closing) {
            return;
        }
        drawing = true;
        if (thread == null) {
            thread = new Thread(this::render, "cleanroom-splash-renderer-0");
            thread.setDaemon(true);
            thread.start();
        }
        notifyAll();
    }

    @Override
    public synchronized void pause() {
        drawing = false;
        notifyAll();
        boolean interrupted = false;
        while (holding) {
            try {
                wait();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public synchronized boolean handOver(Splash.LoadingScreen screen) {
        if (!compatibility || closing || closed || guest != null) {
            return false;
        }
        guest = screen;
        return true;
    }

    @Override
    public void close() {
        Thread thread;
        synchronized (this) {
            closed = true;
            notifyAll();
            thread = this.thread;
        }
        pause();
        if (thread != null) {
            Uninterruptibles.joinUninterruptibly(thread, SplashScreenContainer.THREAD_STOP_TIMEOUT);
        }
        // The game hasn't taken the context back when it fails before it takes the window
        if (SDLVideo.SDL_GL_GetCurrentContext() != context) {
            checkSDL(SDLVideo.SDL_GL_MakeCurrent(window, context), "SDL_GL_MakeCurrent");
            GL.setCapabilities(capabilities);
        }
        closeGuest();
        for (GlSplashRenderer<?, ?> used : failed == null ? List.of(renderer) : List.of(failed, renderer)) {
            try {
                used.close();
            } catch (Exception failure) {
                CleanroomLog.splash().warn("Could not free the splash renderer.", failure);
            }
        }
        SDLEvents.SDL_RemoveEventWatch(watch, 0);
        watch.free();
        screen.stop();
    }

    private GlSplashRenderer<?, ?> shaders() {
        try {
            return new SdlSplashRenderer(gameDirectory, assetsDirectory, assetIndex);
        } catch (Throwable failure) {
            CleanroomLog.splash().warn("Could not start the GL 4.6 splash. Falling back to raster.", failure);
            game.restore();
            return raster();
        }
    }

    private GlSplashRenderer<?, ?> raster() {
        try {
            return new RasterSplashRenderer(gameDirectory, assetsDirectory, assetIndex);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /**
     * Boot draws the view on this thread, and once Minecraft loads the render thread draws it.
     */
    private synchronized boolean threaded() {
        boolean threaded = thread != null;
        Preconditions.checkState(!threaded || drawing && !closed, "The splash isn't drawing");
        return threaded;
    }

    /**
     * @param copy what Copy puts on the clipboard
     * @param open what the open button opens
     * @return Restart or Quit, or null once the player closes the window
     */
    private ReportView.@Nullable Action show(ReportView view, boolean threaded, String copy, @Nullable Path open) {
        report = view;
        try {
            while (true) {
                long frameStart = System.nanoTime();
                SDLEvents.SDL_PumpEvents();
                input(view);
                ReportView.Action action = view.take();
                if (action == ReportView.Action.RESTART || action == ReportView.Action.QUIT) {
                    return action;
                }
                if (action == ReportView.Action.COPY) {
                    if (SDLClipboard.SDL_SetClipboardText(copy)) {
                        view.copied();
                    } else {
                        CleanroomLog.splash().warn("Could not copy the report: {}", SDLError.SDL_GetError());
                    }
                } else if (action != null && open != null && !SDLMisc.SDL_OpenURL(open.toUri().toString())) {
                    CleanroomLog.splash().warn("Could not open {}: {}", open, SDLError.SDL_GetError());
                }
                if (threaded ? closing : !frame()) {
                    return null;
                }
                LockSupport.parkNanos(SplashScreenContainer.FRAME_NANOS - (System.nanoTime() - frameStart));
            }
        } finally {
            report = null;
        }
    }

    /**
     * Takes the mouse events off the queue, so none reach the game after a restart.
     */
    private void input(ReportView view) {
        int[] size = windowSize();
        SplashLayout.Letterbox layout = SplashLayout.Letterbox.of(size[0], size[1]);
        // Events count in window coordinates, which the pixel density turns into pixels
        float density = SDLVideo.SDL_GetWindowPixelDensity(window);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_Event.Buffer events = SDL_Event.malloc(16, stack);
            int count;
            while ((count = SDLEvents.SDL_PeepEvents(events, SDLEvents.SDL_GETEVENT, SDLEvents.SDL_EVENT_MOUSE_MOTION,
                            SDLEvents.SDL_EVENT_MOUSE_WHEEL))
                    > 0) {
                for (int i = 0; i < count; i++) {
                    SDL_Event event = events.get(i);
                    switch (event.type()) {
                        case SDLEvents.SDL_EVENT_MOUSE_MOTION ->
                                view.pointer((event.motion().x() * density - layout.x()) / layout.scale(),
                                        (event.motion().y() * density - layout.y()) / layout.scale());
                        case SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN, SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP -> {
                            SDL_MouseButtonEvent button = event.button();
                            if (button.button() == SDLMouse.SDL_BUTTON_LEFT) {
                                view.pointer((button.x() * density - layout.x()) / layout.scale(),
                                        (button.y() * density - layout.y()) / layout.scale());
                                if (button.down()) {
                                    view.press();
                                } else {
                                    view.release();
                                }
                            }
                        }
                        case SDLEvents.SDL_EVENT_MOUSE_WHEEL -> {
                            SDL_MouseWheelEvent wheel = event.wheel();
                            view.scroll(wheel.direction() == SDLMouse.SDL_MOUSEWHEEL_FLIPPED ? -wheel.y() : wheel.y());
                        }
                        default -> { }
                    }
                }
            }
            if (SDLEvents.SDL_PeepEvents(events, SDLEvents.SDL_GETEVENT, SDLEvents.SDL_EVENT_WINDOW_MOUSE_LEAVE,
                            SDLEvents.SDL_EVENT_WINDOW_MOUSE_LEAVE)
                    > 0) {
                view.leave();
            }
        }
    }

    /**
     * Draws with the window's context whenever the main thread hands it over, and gives it back with the game's
     * GL state as it was.
     */
    private void render() {
        while (true) {
            synchronized (this) {
                while (!drawing && !closed) {
                    waitQuietly(0);
                }
                if (closed) {
                    return;
                }
                holding = true;
            }
            try {
                checkSDL(SDLVideo.SDL_GL_MakeCurrent(window, context), "SDL_GL_MakeCurrent");
                GL.setCapabilities(capabilities);
                GlSplashRenderer<?, ?> attached = renderer;
                attached.attach();
                GlSnapshot saved = GlSnapshot.capture();
                try {
                    while (true) {
                        long frameStart = System.nanoTime();
                        synchronized (this) {
                            if (!drawing || closed) {
                                break;
                            }
                        }
                        if (!closing) {
                            draw();
                        }
                        long remaining = frameNanos() - (System.nanoTime() - frameStart);
                        synchronized (this) {
                            if (drawing && !closed && remaining > 0) {
                                waitQuietly(Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                            }
                        }
                    }
                } finally {
                    saved.restore();
                    GL11.glFinish();
                    attached.detach();
                }
            } catch (Throwable failure) {
                CleanroomLog.splash().warn("The splash stopped drawing.", failure);
                synchronized (this) {
                    closed = true;
                }
            } finally {
                SDLVideo.SDL_GL_MakeCurrent(window, 0L);
                GL.setCapabilities(null);
                synchronized (this) {
                    holding = false;
                    notifyAll();
                }
            }
        }
    }

    private void render(int width, int height) {
        prepare();
        renderer.render(width, height, screen.nextFrame(),
                SplashLayout.MINECRAFT_STYLE ? SplashPalette.MINECRAFT : SplashPalette.of(dark), report);
    }

    private void waitQuietly(long millis) {
        try {
            wait(millis);
        } catch (InterruptedException e) {
            closed = true;
        }
    }

    /**
     * Sets what the renderer needs, whatever the game left.
     */
    private void prepare() {
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        if (capabilities.OpenGL30) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        }
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        if (compatibility) {
            GL11.glDisable(GL11.GL_ALPHA_TEST);
        }
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glColorMask(true, true, true, true);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    private int[] windowSize() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            checkSDL(SDLVideo.SDL_GetWindowSizeInPixels(window, width, height), "SDL_GetWindowSizeInPixels");
            return new int[] { width.get(0), height.get(0) };
        }
    }

    private void draw() {
        int[] size = windowSize();
        int width = size[0];
        int height = size[1];
        // A minimized window has no size
        if (width <= 0 || height <= 0) {
            return;
        }
        if (report != null || !drawGuest(width, height)) {
            drawSplash(width, height);
        }
        checkSDL(SDLVideo.SDL_GL_SwapWindow(window), "SDL_GL_SwapWindow");
    }

    /**
     * @return false when there is no guest, or its frame failed and the splash draws from now on
     */
    private boolean drawGuest(int width, int height) {
        Splash.LoadingScreen guest = this.guest;
        if (guest == null) {
            return false;
        }
        if (!guestShown) {
            guestShown = true;
            drawSplash(width, height);
            crossFade = new SplashCrossFade(width, height);
            return true;
        }
        GlSnapshot saved = GlSnapshot.capture();
        try {
            prepare();
            guest.frame(width, height);
            if (crossFade != null) {
                prepare();
                if (!crossFade.draw(width, height)) {
                    closeCrossFade();
                }
            }
            return true;
        } catch (Throwable failure) {
            CleanroomLog.splash().warn("The loading screen stopped drawing, so the splash takes over.", failure);
            closeGuest();
            return false;
        } finally {
            saved.restore();
        }
    }

    private void closeGuest() {
        Splash.LoadingScreen guest = this.guest;
        this.guest = null;
        if (guest != null) {
            try {
                guest.close();
            } catch (Throwable failure) {
                CleanroomLog.splash().warn("Could not free the loading screen.", failure);
            }
        }
        closeCrossFade();
    }

    private void closeCrossFade() {
        if (crossFade != null) {
            crossFade.close();
            crossFade = null;
        }
    }

    private long frameNanos() {
        Splash.LoadingScreen guest = this.guest;
        if (guest == null || report != null) {
            return SplashScreenContainer.FRAME_NANOS;
        }
        // A screen with few frames still fades in smoothly
        return crossFade == null ? guest.frameNanos() : Math.min(guest.frameNanos(), SplashScreenContainer.FRAME_NANOS);
    }

    private void drawSplash(int width, int height) {
        try {
            render(width, height);
        } catch (Throwable failure) {
            if (!(renderer instanceof SdlSplashRenderer)) {
                throw failure;
            }
            CleanroomLog.splash().warn("The GL 4.6 splash stopped drawing. Falling back to raster.", failure);
            GlSplashRenderer<?, ?> raster = raster();
            // The main thread owns the failed renderer's GL resources and frees them in close
            failed = renderer;
            renderer = raster;
            render(width, height);
        }
    }

    private void icon() {
        try {
            boolean set = SplashImages.decode(SplashImages.resource(SplashImages.LOGO), (pixels, width, height) -> {
                // SDL names RGBA bytes by their packed little-endian word
                SDL_Surface surface = SDLSurface.SDL_CreateSurfaceFrom(width, height,
                        SDLPixels.SDL_PIXELFORMAT_ABGR8888, pixels, width * 4);
                if (surface == null) {
                    return false;
                }
                try {
                    return SDLVideo.SDL_SetWindowIcon(window, surface);
                } finally {
                    SDLSurface.SDL_DestroySurface(surface);
                }
            });
            if (!set) {
                CleanroomLog.splash().debug("Could not set the splash's icon: {}", SDLError.SDL_GetError());
            }
        } catch (IOException failure) {
            CleanroomLog.splash().debug("Could not load the splash's icon.", failure);
        }
    }

}
