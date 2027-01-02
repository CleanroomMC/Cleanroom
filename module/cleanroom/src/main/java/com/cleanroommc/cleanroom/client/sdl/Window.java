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

import com.cleanroommc.cleanroom.boot.splash.GameWindow;
import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.client.sdl.events.MouseEvent;
import com.cleanroommc.cleanroom.client.sdl.events.WindowEvent;
import com.cleanroommc.cleanroom.client.sdl.input.virtual.Text;
import com.cleanroommc.cleanroom.client.sdl.internal.Surfaces;
import com.cleanroommc.cleanroom.client.sdl.video.Display;
import com.cleanroommc.cleanroom.client.sdl.video.DisplayMode;
import com.cleanroommc.cleanroom.config.ClientConfig;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.lwjgly.spi.WindowBridge;
import com.cleanroommc.platformutils.Platform;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLStdinc;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLTimer;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_KeyboardEvent;
import org.lwjgl.sdl.SDL_MouseButtonEvent;
import org.lwjgl.sdl.SDL_MouseMotionEvent;
import org.lwjgl.sdl.SDL_MouseWheelEvent;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.sdl.SDL_TextEditingCandidatesEvent;
import org.lwjgl.sdl.SDL_TextEditingEvent;
import org.lwjgl.sdl.SDL_TextInputEvent;
import org.lwjgl.sdl.SDL_WindowEvent;
import org.lwjgl.system.MemoryStack;

import java.awt.image.BufferedImage;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * The single SDL window, OpenGL context and event pump owned by Cleanroom.
 */
public final class Window {

    private static final int MAX_SCANCODES = 512;
    private static final int MAX_MOUSE_BUTTONS = 8;

    private static volatile Window main;

    private final long handle;
    private final long glContext;
    private final int id;
    private final LegacyInputQueues legacy = new LegacyInputQueues();
    private final Text text = new Text(this);
    private final boolean[] keys = new boolean[MAX_SCANCODES];
    private final boolean[] buttons = new boolean[MAX_MOUSE_BUTTONS + 1];
    private final WheelAxis wheelX = new WheelAxis();
    private final WheelAxis wheelY = new WheelAxis();

    private String title;
    private int width;
    private int height;
    private int pixelWidth;
    private int pixelHeight;
    private float mouseX;
    private float mouseY;
    private float opacity = 1.0F;
    private boolean focused = true;
    private boolean closeRequested;
    private boolean resized;
    private boolean exposed;
    private boolean fullscreen;
    private boolean covering;
    private boolean borderless;
    private boolean minimized;
    private boolean maximized;
    private int restoreX;
    private int restoreY;
    private int restoreWidth;
    private int restoreHeight;
    private boolean hidden;
    private boolean resizable;
    private boolean alwaysOnTop;
    private boolean mouseGrabbed;
    private boolean mouseWarped;
    private float grabGlobalX = Float.NaN;
    private float grabGlobalY = Float.NaN;
    private boolean mouseInside = true;

    private volatile boolean closed;

    private Window(long handle, long glContext, String title, int width, int height) {
        this.handle = handle;
        this.glContext = glContext;
        this.id = SDLVideo.SDL_GetWindowID(handle);
        this.title = title;
        this.width = width;
        this.height = height;
        this.pixelWidth = width;
        this.pixelHeight = height;
    }

    static Builder builder() {
        return new Builder();
    }

    static Window main() {
        return main;
    }

    static void closeMain() {
        Window current = main;
        if (current != null) {
            current.close();
        }
    }

    /**
     * @return the context the game draws with, 0 if this window has none. While the splash screen runs it is current on
     *         another thread.
     */
    public long glContext() {
        return this.glContext;
    }

    public long handle() {
        this.ensureOpen();
        return handle;
    }

    /**
     * Returns the platform window handle rather than SDL's opaque window pointer.
     */
    public long nativeHandle() {
        return nativeWindow().handle();
    }

    /**
     * @return which compositor owns the native handle, and the handle itself
     */
    public NativeWindow nativeWindow() {
        this.ensureOpen();
        int properties = SDLVideo.SDL_GetWindowProperties(handle);
        if (properties == 0) {
            return NativeWindow.UNKNOWN;
        }
        for (Compositor compositor : Compositor.values()) {
            if (compositor == Compositor.UNKNOWN) {
                continue;
            }
            long value = compositor.pointer()
                    ? SDLProperties.SDL_GetPointerProperty(properties, compositor.property(), 0L)
                    : SDLProperties.SDL_GetNumberProperty(properties, compositor.property(), 0L);
            if (value != 0L) {
                return new NativeWindow(compositor, value);
            }
        }
        return NativeWindow.UNKNOWN;
    }

    public synchronized int width() {
        return width;
    }

    public synchronized int height() {
        return height;
    }

    public synchronized int pixelWidth() {
        return pixelWidth;
    }

    public synchronized int pixelHeight() {
        return pixelHeight;
    }

    public synchronized String title() {
        return title;
    }

    public synchronized Window title(String title) {
        this.ensureOpen();
        SDL.check(SDLVideo.SDL_SetWindowTitle(this.handle, title), "SDL_SetWindowTitle");
        this.title = title;
        return this;
    }

    public synchronized boolean focused() {
        return focused;
    }

    public synchronized boolean minimized() {
        return minimized;
    }

    public synchronized boolean closeRequested() {
        // The game window stays hidden while Minecraft loads, so closing the splash closes the game
        return closeRequested || this == main && Splash.closeRequested();
    }

    public synchronized boolean fullscreen() {
        return fullscreen || covering;
    }

    public synchronized Window fullscreen(boolean fullscreen) {
        this.ensureOpen();
        if (!fullscreen && this.covering) {
            return coverDisplay(false, 0);
        }
        if (fullscreen && this.covering) {
            this.coverDisplay(false, 0);
        }
        if (SDL.tryCheck(SDLVideo.SDL_SetWindowFullscreen(this.handle, fullscreen), "SDL_SetWindowFullscreen")) {
            this.fullscreen = fullscreen;
            this.syncState();
        }
        return this;
    }

    public synchronized boolean borderless() {
        return borderless;
    }

    public synchronized Window borderless(boolean borderless) {
        this.ensureOpen();
        if (SDL.tryCheck(SDLVideo.SDL_SetWindowBordered(this.handle, !borderless), "SDL_SetWindowBordered")) {
            this.borderless = borderless;
            SDL.events().post(new WindowEvent.Borderless(this, SDLTimer.SDL_GetTicksNS(), borderless));
        }
        return this;
    }

    public synchronized boolean maximized() {
        return maximized;
    }

    public synchronized boolean hidden() {
        return hidden;
    }

    public synchronized boolean resizable() {
        return resizable;
    }

    public synchronized Window resizable(boolean resizable) {
        this.ensureOpen();
        if (SDL.tryCheck(SDLVideo.SDL_SetWindowResizable(this.handle, resizable), "SDL_SetWindowResizable")) {
            this.resizable = resizable;
        }
        return this;
    }

    public synchronized boolean alwaysOnTop() {
        return alwaysOnTop;
    }

    public synchronized Window alwaysOnTop(boolean alwaysOnTop) {
        this.ensureOpen();
        if (SDL.tryCheck(SDLVideo.SDL_SetWindowAlwaysOnTop(this.handle, alwaysOnTop), "SDL_SetWindowAlwaysOnTop")) {
            this.alwaysOnTop = alwaysOnTop;
        }
        return this;
    }

    public synchronized boolean mouseInside() {
        return mouseInside;
    }

    public synchronized boolean consumeResized() {
        boolean value = this.resized;
        this.resized = false;
        return value;
    }

    public synchronized boolean consumeExposed() {
        boolean value = this.exposed;
        this.exposed = false;
        return value;
    }

    public synchronized Window size(int width, int height) {
        this.ensureOpen();
        if (SDL.isAndroid()) {
            // Android SDL windows are fullscreen surfaces
            SDL.tryCheck(SDLVideo.SDL_SetWindowSize(this.handle, width, height), "SDL_SetWindowSize");
        } else {
            SDL.check(SDLVideo.SDL_SetWindowSize(this.handle, width, height), "SDL_SetWindowSize");
        }
        this.refreshSize();
        return this;
    }

    public synchronized int[] position() {
        this.ensureOpen();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer x = stack.mallocInt(1);
            IntBuffer y = stack.mallocInt(1);
            if (!SDL.tryCheck(SDLVideo.SDL_GetWindowPosition(this.handle, x, y), "SDL_GetWindowPosition")) {
                return new int[] { 0, 0 };
            }
            return new int[] { x.get(0), y.get(0) };
        }
    }

    public synchronized Window position(int x, int y) {
        this.ensureOpen();
        SDL.tryCheck(SDLVideo.SDL_SetWindowPosition(this.handle, x, y), "SDL_SetWindowPosition");
        return this;
    }

    public synchronized Window minimumSize(int width, int height) {
        this.ensureOpen();
        SDL.tryCheck(SDLVideo.SDL_SetWindowMinimumSize(this.handle, width, height), "SDL_SetWindowMinimumSize");
        return this;
    }

    public synchronized Window maximumSize(int width, int height) {
        this.ensureOpen();
        SDL.tryCheck(SDLVideo.SDL_SetWindowMaximumSize(this.handle, width, height), "SDL_SetWindowMaximumSize");
        return this;
    }

    public synchronized Window opacity(float opacity) {
        this.ensureOpen();
        if (SDL.tryCheck(SDLVideo.SDL_SetWindowOpacity(this.handle, opacity), "SDL_SetWindowOpacity")) {
            this.opacity = opacity;
        }
        return this;
    }

    public synchronized float opacity() {
        return opacity;
    }

    public synchronized Window show() {
        this.ensureOpen();
        SDL.check(SDLVideo.SDL_ShowWindow(this.handle), "SDL_ShowWindow");
        this.hidden = false;
        return this;
    }

    public synchronized Window hide() {
        this.ensureOpen();
        SDL.check(SDLVideo.SDL_HideWindow(this.handle), "SDL_HideWindow");
        this.hidden = true;
        return this;
    }

    public synchronized Window raise() {
        this.ensureOpen();
        SDL.tryCheck(SDLVideo.SDL_RaiseWindow(this.handle), "SDL_RaiseWindow");
        return this;
    }

    public synchronized Window minimize() {
        this.ensureOpen();
        if (SDL.tryCheck(SDLVideo.SDL_MinimizeWindow(this.handle), "SDL_MinimizeWindow")) {
            this.minimized = true;
            this.maximized = false;
        }
        return this;
    }

    public synchronized Window maximize() {
        this.ensureOpen();
        if (SDL.tryCheck(SDLVideo.SDL_MaximizeWindow(this.handle), "SDL_MaximizeWindow")) {
            this.maximized = true;
            this.minimized = false;
        }
        return this;
    }

    public synchronized Window flash(Flash flash) {
        this.ensureOpen();
        if (flash == null) {
            throw new IllegalArgumentException("Flash cannot be null");
        }
        SDL.tryCheck(SDLVideo.SDL_FlashWindow(this.handle, flash.value), "SDL_FlashWindow");
        return this;
    }

    public synchronized Window progress(Progress state) {
        return progress(state, 0.0F);
    }

    /**
     * Shows on the taskbar, or over the Dock icon on macOS.
     *
     * @param state taskbar progress kind
     * @param value {@code 0..1} when {@code state} is {@link Progress#NORMAL}, {@link Progress#PAUSED} or {@link Progress#ERROR}
     */
    public synchronized Window progress(Progress state, float value) {
        this.ensureOpen();
        if (state == null) {
            throw new IllegalArgumentException("Progress cannot be null");
        }
        if (Platform.current().isMacOS()) {
            DockProgress.set(state, value);
            return this;
        }
        if (SDL.tryCheck(SDLVideo.SDL_SetWindowProgressState(this.handle, state.value), "SDL_SetWindowProgressState")
                && state != Progress.NONE
                && state != Progress.INDETERMINATE) {
            SDL.tryCheck(SDLVideo.SDL_SetWindowProgressValue(this.handle, Math.clamp(value, 0.0F, 1.0F)),
                    "SDL_SetWindowProgressValue");
        }
        return this;
    }

    public synchronized Window icon(BufferedImage... images) {
        this.ensureOpen();
        if (images == null || images.length == 0 || images[0] == null) {
            throw new IllegalArgumentException("At least one icon image is required");
        }
        BufferedImage largest = images[0];
        for (BufferedImage image : images) {
            if (image != null && image.getWidth() * image.getHeight() > largest.getWidth() * largest.getHeight()) {
                largest = image;
            }
        }
        SDL_Surface surface = Surfaces.from(largest);
        try {
            SDL.tryCheck(SDLVideo.SDL_SetWindowIcon(this.handle, surface), "SDL_SetWindowIcon");
        } finally {
            SDLSurface.SDL_DestroySurface(surface);
        }
        return this;
    }

    public synchronized Window icon(Path path) {
        this.ensureOpen();
        if (path == null) {
            throw new IllegalArgumentException("Path cannot be null");
        }
        SDL_Surface surface = SDLSurface.SDL_LoadSurface(path.toAbsolutePath().toString());
        SDL.check(surface != null, "SDL_LoadSurface");
        try {
            SDL.tryCheck(SDLVideo.SDL_SetWindowIcon(this.handle, surface), "SDL_SetWindowIcon");
        } finally {
            SDLSurface.SDL_DestroySurface(surface);
        }
        return this;
    }

    public Display display() {
        this.ensureOpen();
        return SDL.displays().of(SDLVideo.SDL_GetDisplayForWindow(this.handle));
    }

    public float pixelDensity() {
        this.ensureOpen();
        return SDLVideo.SDL_GetWindowPixelDensity(this.handle);
    }

    public float displayScale() {
        this.ensureOpen();
        return SDLVideo.SDL_GetWindowDisplayScale(this.handle);
    }

    public synchronized Window exclusiveFullscreen() {
        this.ensureOpen();
        Display display = this.display();
        if (display != null) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                SDL_DisplayMode mode = SDLVideo.SDL_GetDesktopDisplayMode(display.id());
                if (mode != null && mode.pixel_density() != 1.0F) {
                    int pixelWidth = Math.round(mode.w() * mode.pixel_density());
                    int pixelHeight = Math.round(mode.h() * mode.pixel_density());
                    SDL_DisplayMode closest = SDL_DisplayMode.malloc(stack);
                    if (SDLVideo.SDL_GetClosestFullscreenDisplayMode(display.id(), pixelWidth, pixelHeight,
                                    mode.refresh_rate(), false, closest)
                            && closest.w() == pixelWidth
                            && closest.h() == pixelHeight) {
                        mode = closest;
                    }
                }
                if (mode == null || !SDLVideo.SDL_SetWindowFullscreenMode(this.handle, mode)) {
                    SDLVideo.SDL_SetWindowFullscreenMode(this.handle, null);
                }
            }
        }
        return fullscreen(true);
    }

    /**
     * Covers the current display with a borderless window, or restores the previous windowed geometry.
     * {@code heightAdjust} is added to the display height (the Windows DWM 1-pixel workaround).
     */
    public synchronized Window coverDisplay(boolean cover, int heightAdjust) {
        this.ensureOpen();
        if (cover) {
            if (this.fullscreen) {
                SDL.tryCheck(SDLVideo.SDL_SetWindowFullscreen(this.handle, false), "SDL_SetWindowFullscreen");
                this.fullscreen = false;
                this.syncState();
            }
            if (this.maximized) {
                SDL.tryCheck(SDLVideo.SDL_RestoreWindow(this.handle), "SDL_RestoreWindow");
                this.maximized = false;
                this.syncState();
            }
            if (!this.covering) {
                int[] pos = this.position();
                this.restoreX = pos[0];
                this.restoreY = pos[1];
                this.restoreWidth = this.width;
                this.restoreHeight = this.height;
                this.covering = true;
            }
            Display display = this.display();
            Display.Bounds bounds = display != null
                    ? display.bounds()
                    : new Display.Bounds(this.restoreX, this.restoreY, this.restoreWidth, this.restoreHeight);
            this.borderless(true);
            this.position(bounds.x(), bounds.y());
            this.size(Math.max(1, bounds.width()), Math.max(1, bounds.height() + heightAdjust));
            this.syncState();
            SDL.events().post(new WindowEvent.Fullscreen(this, SDLTimer.SDL_GetTicksNS(), true));
            return this;
        }
        if (this.covering) {
            this.covering = false;
            this.borderless(false);
            this.position(this.restoreX, this.restoreY);
            this.size(Math.max(1, this.restoreWidth), Math.max(1, this.restoreHeight));
            this.syncState();
            SDL.events().post(new WindowEvent.Fullscreen(this, SDLTimer.SDL_GetTicksNS(), false));
        }
        return this;
    }

    /**
     * Exclusive fullscreen using {@code mode}, or borderless desktop fullscreen when {@code mode} is {@code null}.
     */
    public synchronized Window fullscreenMode(DisplayMode mode) {
        this.ensureOpen();
        if (mode == null) {
            SDL.tryCheck(SDLVideo.SDL_SetWindowFullscreenMode(this.handle, null), "SDL_SetWindowFullscreenMode");
            return fullscreen(true);
        }
        PointerBuffer modes = SDLVideo.SDL_GetFullscreenDisplayModes(mode.displayId());
        if (modes == null) {
            return fullscreen(true);
        }
        try {
            SDL_DisplayMode found = null;
            while (modes.hasRemaining()) {
                SDL_DisplayMode candidate = SDL_DisplayMode.createSafe(modes.get());
                if (candidate != null
                        && candidate.w() == mode.width()
                        && candidate.h() == mode.height()
                        && (mode.refreshRate() <= 0
                                || Math.abs(candidate.refresh_rate() - mode.refreshRate()) < 0.5F)) {
                    found = candidate;
                    break;
                }
            }
            if (found != null) {
                SDL.tryCheck(SDLVideo.SDL_SetWindowFullscreenMode(this.handle, found), "SDL_SetWindowFullscreenMode");
            }
        } finally {
            SDLStdinc.SDL_free(modes.rewind());
        }
        return fullscreen(true);
    }

    /**
     * Sets the swap interval of whichever context is current on this thread, which SDL keys to the context rather than
     * to the window. Make this window current first if another context may have taken over the thread.
     */
    public Window vsync(boolean enabled) {
        this.ensureOpen();
        SDL.tryCheck(SDLVideo.SDL_GL_SetSwapInterval(enabled ? 1 : 0), "SDL_GL_SetSwapInterval");
        return this;
    }

    public Window makeCurrent() {
        this.ensureOpen();
        SDL.check(SDLVideo.SDL_GL_MakeCurrent(this.handle, this.glContext), "SDL_GL_MakeCurrent");
        return this;
    }

    public Window releaseContext() {
        if (this.closed) {
            return this;
        }
        SDL.check(SDLVideo.SDL_GL_MakeCurrent(this.handle, 0L), "SDL_GL_MakeCurrent");
        return this;
    }

    public Window swapBuffers() {
        this.ensureOpen();
        SDL.check(SDLVideo.SDL_GL_SwapWindow(this.handle), "SDL_GL_SwapWindow");
        return this;
    }

    public Text text() {
        return this.text;
    }

    void text(SDL_TextInputEvent event) {
        if (event.windowID() == this.id) {
            this.text.committed();
            this.legacy.text(event.textString(), event.timestamp());
        }
    }

    public Window textInput(boolean enabled) {
        this.text.active(enabled);
        return this;
    }

    public synchronized boolean keyDown(int scancode) {
        return scancode >= 0 && scancode < this.keys.length && this.keys[scancode];
    }

    public synchronized boolean mouseButtonDown(int button) {
        return button > 0 && button < this.buttons.length && this.buttons[button];
    }

    public synchronized float mouseX() {
        return mouseX;
    }

    public synchronized float mouseY() {
        return mouseY;
    }

    public synchronized void mousePosition(float x, float y) {
        this.ensureOpen();
        SDLMouse.SDL_WarpMouseInWindow(this.handle, x, y);
        this.mouseX = x;
        this.mouseY = y;
        this.mouseWarped = !this.mouseGrabbed;
    }

    public synchronized void grabMouse(boolean grab) {
        this.ensureOpen();
        SDL.tryCheck(SDLMouse.SDL_SetWindowRelativeMouseMode(handle, grab), "SDL_SetWindowRelativeMouseMode");
        this.mouseGrabbed = grab;
        this.grabGlobalX = Float.NaN;
        this.legacy.resetDeltas();
        this.mouseWarped = true;
    }

    public synchronized boolean mouseGrabbed() {
        return mouseGrabbed;
    }

    public synchronized void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        Arrays.fill(this.keys, false);
        Arrays.fill(this.buttons, false);
        if (this.glContext != 0L) {
            if (SDLVideo.SDL_GL_GetCurrentContext() == this.glContext) {
                SDLVideo.SDL_GL_MakeCurrent(this.handle, 0L);
                GL.setCapabilities(null);
            }
            SDLVideo.SDL_GL_DestroyContext(this.glContext);
        }
        SDLVideo.SDL_DestroyWindow(this.handle);
        synchronized (Window.class) {
            if (main == this) {
                main = null;
            }
        }
    }

    /**
     * Called by the pump before it drains the queue.
     */
    void beginPump() {
        this.ensureOpen();
    }

    /**
     * Called by the pump after it drains the queue.
     */
    void endPump() {
        this.mouseWarped = false;
    }

    void requestClose() {
        this.closeRequested = true;
    }

    void key(SDL_KeyboardEvent event) {
        if (event.windowID() != this.id) {
            return;
        }
        int scancode = event.scancode();
        if (scancode >= 0 && scancode < this.keys.length) {
            this.keys[scancode] = event.down();
        }
        char character = event.down() ? LegacyInputQueues.character(scancode, event.mod(), this.text.active()) : 0;
        this.legacy.key(scancode, event.key(), event.down(), event.repeat(), character, event.timestamp(), event.mod());
    }

    void editing(SDL_TextEditingEvent event) {
        if (event.windowID() == this.id) {
            this.text.editing(event);
        }
    }

    void editingCandidates(SDL_TextEditingCandidatesEvent event) {
        if (event.windowID() == this.id) {
            this.text.editingCandidates(event);
        }
    }

    void motion(SDL_MouseMotionEvent event) {
        if (event.windowID() != this.id) {
            return;
        }
        this.mouseX = event.x();
        this.mouseY = event.y();
        if (this.mouseGrabbed && Platform.current().isMacOS()) {
            this.reassertGrab();
        }
        float dx = this.mouseWarped ? 0.0F : event.xrel();
        float dy = this.mouseWarped ? 0.0F : event.yrel();
        this.mouseWarped = false;
        this.legacy.motion(this.pixelX(this.mouseX), this.pixelY(this.mouseY), dx, dy, event.timestamp());
        SDL.events()
                .post(new MouseEvent.Motion(event.which(), this.id, event.timestamp(), this.mouseX, this.mouseY, dx, dy,
                        event.state()));
    }

    synchronized float pixelX(float x) {
        return x * this.pixelWidth / Math.max(1, this.width);
    }

    synchronized float pixelY(float y) {
        return y * this.pixelHeight / Math.max(1, this.height);
    }

    void button(SDL_MouseButtonEvent event) {
        if (event.windowID() != id) {
            return;
        }
        int button = event.button() & 0xFF;
        this.mouseX = event.x();
        this.mouseY = event.y();
        if (button > 0 && button < this.buttons.length) {
            this.buttons[button] = event.down();
        }
        this.legacy.button(button, event.down(), this.pixelX(this.mouseX), this.pixelY(this.mouseY), event.timestamp());
        SDL.events()
                .post(new MouseEvent.Button(event.which(), this.id, event.timestamp(), this.mouseX, this.mouseY, button,
                        event.down(), event.clicks() & 0xFF));
    }

    void wheel(SDL_MouseWheelEvent event) {
        if (event.windowID() != this.id) {
            return;
        }
        boolean flipped = event.direction() == SDLMouse.SDL_MOUSEWHEEL_FLIPPED;
        int sign = flipped ? -1 : 1;
        float horizontal = event.x() * sign;
        float vertical = event.y() * sign;
        long timestamp = event.timestamp();
        int notchesX = this.wheelX.step(horizontal, timestamp);
        int notchesY = this.wheelY.step(vertical, timestamp);

        // LWJGL 2 kept the OS scroll direction, so multiplying by sign restores it and natural scrolling applies
        // LWJGL 2 mapped horizontal-only wheel events to vertical
        // Only MouseEvent.Wheel sees them here, as horizontal
        // macOS turns shift+wheel into horizontal scrolling, so it no longer scrolls the hotbar or GUIs there
        int legacyNotches = sign * notchesY;
        if (legacyNotches != 0) {
            this.legacy.wheel(this.pixelX(event.mouse_x()), this.pixelY(event.mouse_y()), legacyNotches, timestamp);
        }
        SDL.events()
                .post(new MouseEvent.Wheel(event.which(), this.id, timestamp, event.mouse_x(), event.mouse_y(),
                        horizontal, vertical, notchesX, notchesY, flipped));
    }

    void window(int type, SDL_WindowEvent event) {
        if (event.windowID() != this.id) {
            return;
        }
        switch (type) {
            case SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED -> {
                this.closeRequested = true;
                SDL.events().post(new WindowEvent.CloseRequested(this, event.timestamp()));
            }
            case SDLEvents.SDL_EVENT_WINDOW_RESIZED -> {
                this.width = event.data1();
                this.height = event.data2();
                this.resized = true;
                SDL.events().post(new WindowEvent.Resized(this, event.timestamp(), this.width, this.height));
            }
            case SDLEvents.SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED -> {
                this.pixelWidth = event.data1();
                this.pixelHeight = event.data2();
                this.resized = true;
            }
            case SDLEvents.SDL_EVENT_WINDOW_FOCUS_GAINED -> {
                this.focused = true;
                SDL.events().post(new WindowEvent.Focus(this, event.timestamp(), true));
            }
            case SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST -> {
                this.focused = false;
                this.releaseHeldInput(event.timestamp());
                SDL.events().post(new WindowEvent.Focus(this, event.timestamp(), false));
            }
            case SDLEvents.SDL_EVENT_WINDOW_MINIMIZED -> {
                this.minimized = true;
                this.maximized = false;
            }
            case SDLEvents.SDL_EVENT_WINDOW_MAXIMIZED -> {
                this.maximized = true;
                this.minimized = false;
            }
            case SDLEvents.SDL_EVENT_WINDOW_RESTORED -> {
                this.minimized = false;
                this.maximized = false;
            }
            case SDLEvents.SDL_EVENT_WINDOW_EXPOSED -> this.exposed = true;
            case SDLEvents.SDL_EVENT_WINDOW_SHOWN -> this.hidden = false;
            case SDLEvents.SDL_EVENT_WINDOW_HIDDEN -> this.hidden = true;
            case SDLEvents.SDL_EVENT_WINDOW_MOUSE_ENTER -> this.mouseInside = true;
            case SDLEvents.SDL_EVENT_WINDOW_MOUSE_LEAVE -> this.mouseInside = false;
            case SDLEvents.SDL_EVENT_WINDOW_DISPLAY_CHANGED ->
                    SDL.events().post(new WindowEvent.DisplayChanged(this, event.timestamp(), event.data1()));
            case SDLEvents.SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED ->
                    SDL.events()
                            .post(new WindowEvent.ScaleChanged(this, event.timestamp(),
                                    SDLVideo.SDL_GetWindowDisplayScale(this.handle)));
            case SDLEvents.SDL_EVENT_WINDOW_ENTER_FULLSCREEN -> {
                this.fullscreen = true;
                SDL.events().post(new WindowEvent.Fullscreen(this, event.timestamp(), true));
            }
            case SDLEvents.SDL_EVENT_WINDOW_LEAVE_FULLSCREEN -> {
                this.fullscreen = false;
                if (!this.covering) {
                    SDL.events().post(new WindowEvent.Fullscreen(this, event.timestamp(), false));
                }
            }
            default -> { }
        }
    }

    WindowBridge.KeyEvent nextKeyEvent() {
        return this.legacy.nextKey();
    }

    int queuedKeyEvents() {
        return this.legacy.queuedKeys();
    }

    WindowBridge.MouseEvent nextMouseEvent() {
        return this.legacy.nextMouse();
    }

    int queuedMouseEvents() {
        return this.legacy.queuedMice();
    }

    float takeMouseDeltaX() {
        return this.legacy.takeDeltaX();
    }

    float takeMouseDeltaY() {
        return this.legacy.takeDeltaY();
    }

    float takeMouseWheel() {
        return this.legacy.takeWheel();
    }

    /**
     * SDL's Cocoa backend can skip detaching the cursor from mouse movement and never retry.
     * A detached cursor does not move, so a grabbed cursor that moved means the grab has to be applied again.
     */
    private void reassertGrab() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer x = stack.mallocFloat(1);
            FloatBuffer y = stack.mallocFloat(1);
            SDLMouse.SDL_GetGlobalMouseState(x, y);
            if (Float.isNaN(this.grabGlobalX)) {
                this.grabGlobalX = x.get(0);
                this.grabGlobalY = y.get(0);
            } else if (x.get(0) != this.grabGlobalX || y.get(0) != this.grabGlobalY) {
                SDLMouse.SDL_SetWindowRelativeMouseMode(this.handle, false);
                SDLMouse.SDL_SetWindowRelativeMouseMode(this.handle, true);
                this.grabGlobalX = Float.NaN;
            }
        }
    }

    private void releaseHeldInput(long timestampNs) {
        for (int scancode = 0; scancode < this.keys.length; scancode++) {
            if (this.keys[scancode]) {
                this.keys[scancode] = false;
                this.legacy.key(scancode, 0, false, false, (char) 0, timestampNs, (short) 0);
            }
        }
        for (int button = 1; button < this.buttons.length; button++) {
            if (this.buttons[button]) {
                this.buttons[button] = false;
                this.legacy.button(button, false, this.pixelX(this.mouseX), this.pixelY(this.mouseY), timestampNs);
            }
        }
    }

    /**
     * @throws IllegalStateException if the window is closed, rather than letting SDL fail on a freed handle
     */
    private void ensureOpen() {
        if (this.closed) {
            throw new IllegalStateException("Cleanroom's SDL window is closed");
        }
    }

    private void syncState() {
        SDLVideo.SDL_SyncWindow(this.handle);
        this.refreshSize();
    }

    private void refreshSize() {
        int previousWidth = this.width;
        int previousHeight = this.height;
        int previousPixelWidth = this.pixelWidth;
        int previousPixelHeight = this.pixelHeight;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            if (SDLVideo.SDL_GetWindowSize(this.handle, w, h)) {
                this.width = w.get(0);
                this.height = h.get(0);
            }
            if (SDLVideo.SDL_GetWindowSizeInPixels(this.handle, w, h)) {
                this.pixelWidth = w.get(0);
                this.pixelHeight = h.get(0);
            }
        }
        if (this.width != previousWidth
                || this.height != previousHeight
                || this.pixelWidth != previousPixelWidth
                || this.pixelHeight != previousPixelHeight) {
            this.resized = true;
        }
    }

    /**
     * Attention request passed to {@link #flash(Flash)}.
     */
    public enum Flash {

        CANCEL(SDLVideo.SDL_FLASH_CANCEL),
        BRIEFLY(SDLVideo.SDL_FLASH_BRIEFLY),
        UNTIL_FOCUSED(SDLVideo.SDL_FLASH_UNTIL_FOCUSED);

        private final int value;

        Flash(int value) {
            this.value = value;
        }

        public int value() {
            return value;
        }

    }

    /**
     * Taskbar/dock progress passed to {@link #progress(Progress, float)}.
     */
    public enum Progress {

        NONE(SDLVideo.SDL_PROGRESS_STATE_NONE),
        INDETERMINATE(SDLVideo.SDL_PROGRESS_STATE_INDETERMINATE),
        NORMAL(SDLVideo.SDL_PROGRESS_STATE_NORMAL),
        PAUSED(SDLVideo.SDL_PROGRESS_STATE_PAUSED),
        ERROR(SDLVideo.SDL_PROGRESS_STATE_ERROR);

        private final int value;

        Progress(int value) {
            this.value = value;
        }

        public int value() {
            return value;
        }

    }

    /**
     * Turns fractional wheel input into whole notches.
     * <p>
     * High-resolution wheels report one notch as several fractional events.
     * LWJGL 2 consumers treat every wheel event as a single step.
     * SDL truncates and carry remainders across direction changes and pauses which swallows the notches.
     * This remainder starts fresh on reversal or a new gesture, and halves round away from zero.
     */
    private static final class WheelAxis {

        private static final long GESTURE_GAP_NS = 250_000_000L;

        private float residual;
        private float direction;
        private long timestamp;

        int step(float amount, long timestamp) {
            if (amount == 0.0F) {
                return 0;
            }
            if (amount * this.direction < 0.0F || timestamp - this.timestamp > GESTURE_GAP_NS) {
                this.residual = 0.0F;
            }
            this.direction = Math.signum(amount);
            this.timestamp = timestamp;
            this.residual += amount;
            int notches = (int) Math.signum(this.residual) * Math.round(Math.abs(this.residual));
            this.residual -= notches;
            return notches;
        }

    }

    public static final class Builder {

        private String title = "Window";
        private int width = 800;
        private int height = 600;
        private boolean resizable;
        private boolean hidden;
        private boolean fullscreen;
        private boolean vsync;
        private GLConfig gl;

        private Builder() { }

        public Builder title(String title) {
            this.title = title;
            return this;
        }

        public Builder size(int width, int height) {
            this.width = width;
            this.height = height;
            return this;
        }

        public Builder resizable() {
            resizable = true;
            return this;
        }

        public Builder hidden() {
            this.hidden = true;
            return this;
        }

        public Builder fullscreen() {
            this.fullscreen = true;
            return this;
        }

        public Builder vsync(boolean vsync) {
            this.vsync = vsync;
            return this;
        }

        public Builder openGL() {
            return openGL(_ -> { });
        }

        public Builder openGL(Consumer<GLConfig> configure) {
            this.gl = new GLConfig();
            configure.accept(this.gl);
            return this;
        }

        public Window build() {
            synchronized (Window.class) {
                if (main != null) {
                    throw new IllegalStateException("Cleanroom's SDL window already exists");
                }
                return create();
            }
        }

        private Window create() {
            SDL.ensureVideo();
            // Boot opened the window for the splash, with the GL setup it read from the client config
            GameWindow adopted = Splash.takeWindow();
            long handle;
            boolean hidden;
            if (adopted != null) {
                handle = adopted.window();
                hidden = (SDLVideo.SDL_GetWindowFlags(handle) & SDLVideo.SDL_WINDOW_HIDDEN) != 0;
                SDL.tryCheck(SDLVideo.SDL_SetWindowTitle(handle, this.title), "SDL_SetWindowTitle");
                SDL.tryCheck(SDLVideo.SDL_SetWindowResizable(handle, this.resizable), "SDL_SetWindowResizable");
                if (this.fullscreen) {
                    SDL.tryCheck(SDLVideo.SDL_SetWindowFullscreen(handle, true), "SDL_SetWindowFullscreen");
                }
            } else {
                // Shown once the boot splash closes
                hidden = this.hidden || Splash.showing();
                long flags = SDLVideo.SDL_WINDOW_HIGH_PIXEL_DENSITY;
                if (this.gl != null) {
                    this.gl.apply();
                    flags |= SDLVideo.SDL_WINDOW_OPENGL;
                }
                if (this.resizable) {
                    flags |= SDLVideo.SDL_WINDOW_RESIZABLE;
                }
                if (hidden) {
                    flags |= SDLVideo.SDL_WINDOW_HIDDEN;
                }
                if (this.fullscreen) {
                    flags |= SDLVideo.SDL_WINDOW_FULLSCREEN;
                }
                if (ClientConfig.windowStartMaximized) {
                    flags |= SDLVideo.SDL_WINDOW_MAXIMIZED;
                }
                handle = SDL.checkHandle(SDLVideo.SDL_CreateWindow(this.title, this.width, this.height, flags),
                        "SDL_CreateWindow");
            }
            long context = adopted != null ? adopted.context() : 0L;
            boolean created = false;
            try {
                if (adopted == null && this.gl != null) {
                    context = this.gl.createContext(handle);
                }
                if (context != 0L) {
                    SDL.check(SDLVideo.SDL_GL_MakeCurrent(handle, context), "SDL_GL_MakeCurrent");
                    SDL.tryCheck(SDLVideo.SDL_GL_SetSwapInterval(this.vsync ? 1 : 0), "SDL_GL_SetSwapInterval");
                    // Bare GLES context LWJGL still returns capabilities
                    if (!GL.createCapabilities().OpenGL11) {
                        throw new IllegalStateException("The graphics driver does not provide desktop OpenGL. "
                                        + "A translation layer such as GL4ES is required.");
                    }
                }
                Window window = new Window(handle, context, this.title, this.width, this.height);
                window.fullscreen = this.fullscreen;
                window.hidden = hidden;
                window.resizable = this.resizable;
                window.refreshSize();
                main = window;
                created = true;
                return window;
            } finally {
                if (!created && adopted == null) {
                    GL.setCapabilities(null);
                    if (context != 0L) {
                        SDLVideo.SDL_GL_DestroyContext(context);
                    }
                    SDLVideo.SDL_DestroyWindow(handle);
                }
            }
        }

    }

    public static final class GLConfig {

        private int major = ClientConfig.openGlVersionMajor;
        private int minor = ClientConfig.openGlVersionMinor;
        private boolean core = !ClientConfig.openGlCompatProfile;
        private int depthBits = GameWindow.DEPTH_BITS;
        private int stencilBits = GameWindow.STENCIL_BITS;

        private GLConfig() { }

        private static void attribute(int attribute, int value) {
            SDL.check(SDLVideo.SDL_GL_SetAttribute(attribute, value), "SDL_GL_SetAttribute(" + attribute + ")");
        }

        public GLConfig version(int major, int minor) {
            this.major = major;
            this.minor = minor;
            return this;
        }

        public GLConfig coreProfile() {
            core = true;
            return this;
        }

        public GLConfig compatibilityProfile() {
            core = false;
            return this;
        }

        public GLConfig depthBits(int depthBits) {
            this.depthBits = depthBits;
            return this;
        }

        public GLConfig stencilBits(int stencilBits) {
            this.stencilBits = stencilBits;
            return this;
        }

        private void apply() {
            GameWindow.attributes(depthBits, stencilBits, ClientConfig.openGlDebugContext);
        }

        private long createContext(long handle) {
            long context = GameWindow.createContext(handle, this.major, this.minor, this.core);
            if (context != 0L) {
                return context;
            }
            CleanroomLog.sdl3()
                    .warn("No desktop OpenGL context could be created, falling back to GLES 2. "
                                    + "This only works with a desktop OpenGL translation layer such as GL4ES.");
            attribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, 2);
            attribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, 0);
            attribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, SDLVideo.SDL_GL_CONTEXT_PROFILE_ES);
            return SDL.checkHandle(SDLVideo.SDL_GL_CreateContext(handle), "SDL_GL_CreateContext");
        }

    }

}
