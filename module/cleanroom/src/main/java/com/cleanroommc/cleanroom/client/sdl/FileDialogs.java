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

import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.api.list.objs.ObjList;

import org.lwjgl.sdl.SDLDialog;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLMessageBox;
import org.lwjgl.sdl.SDL_DialogFileCallback;
import org.lwjgl.sdl.SDL_DialogFileFilter;
import org.lwjgl.sdl.SDL_MainThreadCallback;
import org.lwjgl.sdl.SDL_MessageBoxButtonData;
import org.lwjgl.sdl.SDL_MessageBoxData;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.Pointer;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Native message boxes and file dialogs.
 *
 * <p>File dialogs complete on a later {@link Pump#pump()} and invoke {@code onResult} on that thread.
 */
public final class FileDialogs {

    public record Filter(String name, String pattern) implements Named { }

    public record Button(int id, String text, boolean isDefault, boolean isEscape) {

        public Button(int id, String text) {
            this(id, text, false, false);
        }

    }

    private static final ObjList<Runnable> PENDING = ObjList.concurrent();

    public void error(String title, String message) {
        box(SDLMessageBox.SDL_MESSAGEBOX_ERROR, title, message);
    }

    public void warn(String title, String message) {
        box(SDLMessageBox.SDL_MESSAGEBOX_WARNING, title, message);
    }

    public void info(String title, String message) {
        box(SDLMessageBox.SDL_MESSAGEBOX_INFORMATION, title, message);
    }

    /**
     * Blocking custom button box.
     *
     * @return the id of the button that was pressed, or {@code -1} if the box was dismissed
     */
    public int ask(String title, String message, Button... buttons) {
        if (buttons == null || buttons.length == 0) {
            throw new IllegalArgumentException("At least one button is required");
        }
        // A stack trace can outgrow the memory stack
        ByteBuffer text = MemoryUtil.memUTF8(message == null ? "" : message);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_MessageBoxButtonData.Buffer nativeButtons = SDL_MessageBoxButtonData.calloc(buttons.length, stack);
            for (int i = 0; i < buttons.length; i++) {
                Button button = buttons[i];
                int flags = 0;
                if (button.isDefault()) {
                    flags |= SDLMessageBox.SDL_MESSAGEBOX_BUTTON_RETURNKEY_DEFAULT;
                }
                if (button.isEscape()) {
                    flags |= SDLMessageBox.SDL_MESSAGEBOX_BUTTON_ESCAPEKEY_DEFAULT;
                }
                nativeButtons.get(i).flags(flags).buttonID(button.id()).text(stack.UTF8(button.text()));
            }
            SDL_MessageBoxData data = SDL_MessageBoxData.calloc(stack);
            data.flags(0)
                    .window(parentHandle())
                    .title(stack.UTF8(title == null ? "" : title))
                    .message(text)
                    .buttons(nativeButtons);
            IntBuffer pressed = stack.mallocInt(1);
            SDL.check(SDLMessageBox.SDL_ShowMessageBox(data, pressed), "SDL_ShowMessageBox");
            return pressed.get(0);
        } finally {
            MemoryUtil.memFree(text);
        }
    }

    public void openFile(ObjList<Filter> filters, boolean many, Consumer<ObjList<Path>> onResult) {
        fileDialog(filters, many, null, true, false, onPump(onResult));
    }

    public void saveFile(ObjList<Filter> filters, String defaultLocation, Consumer<ObjList<Path>> onResult) {
        fileDialog(filters, false, defaultLocation, false, false, onPump(onResult));
    }

    public void openFolder(boolean many, Consumer<ObjList<Path>> onResult) {
        fileDialog(ObjList.of(), many, null, false, true, onPump(onResult));
    }

    /**
     * Blocking {@link #openFile}, for callers that expect an answer in place.
     *
     * @return the chosen paths, empty when cancelled
     */
    public ObjList<Path> openFileAndWait(ObjList<Filter> filters, boolean many, String location) {
        return await(onResult -> fileDialog(filters, many, location, true, false, onResult));
    }

    /**
     * Blocking {@link #saveFile}, for callers that expect an answer in place.
     *
     * @return the chosen path, empty when cancelled
     */
    public ObjList<Path> saveFileAndWait(ObjList<Filter> filters, String defaultLocation) {
        return await(onResult -> fileDialog(filters, false, defaultLocation, false, false, onResult));
    }

    /**
     * Blocking {@link #openFolder}, for callers that expect an answer in place.
     *
     * @return the chosen paths, empty when cancelled
     */
    public ObjList<Path> openFolderAndWait(boolean many, String location) {
        return await(onResult -> fileDialog(ObjList.of(), many, location, false, true, onResult));
    }

    /**
     * SDL only shows dialogs from the main thread, and some platforms answer during its event pump. The main thread
     * pumps here until the answer comes. Any other thread has the main thread open the dialog and waits for its pump.
     */
    private static ObjList<Path> await(Consumer<Consumer<ObjList<Path>>> show) {
        CompletableFuture<ObjList<Path>> answer = new CompletableFuture<>();
        if (SDLInit.SDL_IsMainThread()) {
            show.accept(answer::complete);
            while (!answer.isDone()) {
                SDLEvents.SDL_PumpEvents();
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            }
        } else {
            try (SDL_MainThreadCallback onMain = SDL_MainThreadCallback.create(_ -> {
                try {
                    show.accept(answer::complete);
                } catch (RuntimeException e) {
                    answer.completeExceptionally(e);
                }
            })) {
                SDL.check(SDLInit.SDL_RunOnMainThread(onMain, 0L, true), "SDL_RunOnMainThread");
            }
        }
        return answer.join();
    }

    /**
     * Runs the results of finished dialogs and releases their native memory.
     */
    static void pump() {
        for (int left = PENDING.size(); left > 0; left--) {
            PENDING.removeFirst().run();
        }
    }

    /**
     * SDL may answer on a thread of its own.
     */
    private static Consumer<ObjList<Path>> onPump(Consumer<ObjList<Path>> onResult) {
        if (onResult == null) {
            throw new IllegalArgumentException("onResult cannot be null");
        }
        return paths -> PENDING.add(() -> onResult.accept(paths));
    }

    private static void fileDialog(ObjList<Filter> filters, boolean many, String location, boolean openFile,
            boolean folder, Consumer<ObjList<Path>> onResult) {
        ObjList<ByteBuffer> strings = ObjList.create();
        SDL_DialogFileFilter.Buffer nativeFilters = null;
        if (filters != null && !filters.isEmpty()) {
            nativeFilters = SDL_DialogFileFilter.calloc(filters.size());
            for (int i = 0; i < filters.size(); i++) {
                Filter filter = filters.get(i);
                ByteBuffer name = MemoryUtil.memUTF8(filter.name());
                ByteBuffer pattern = MemoryUtil.memUTF8(filter.pattern());
                strings.add(name);
                strings.add(pattern);
                nativeFilters.get(i).name(name).pattern(pattern);
            }
        }
        ByteBuffer where = location == null || location.isEmpty() ? null : MemoryUtil.memUTF8(location);
        if (where != null) {
            strings.add(where);
        }

        SDL_DialogFileFilter.Buffer ownedFilters = nativeFilters;
        SDL_DialogFileCallback[] holder = new SDL_DialogFileCallback[1];
        holder[0] = SDL_DialogFileCallback.create((userdata, filelist, filter) -> {
            SDL_DialogFileCallback callback = holder[0];
            try {
                onResult.accept(readPaths(filelist));
            } finally {
                // One pump later, since SDL's thread is still returning through the callback
                PENDING.add(() -> PENDING.add(() -> release(callback, ownedFilters, strings)));
            }
        });
        try {
            long parent = parentHandle();
            if (folder) {
                SDLDialog.SDL_ShowOpenFolderDialog(holder[0], 0L, parent, where, many);
            } else if (openFile) {
                SDLDialog.SDL_ShowOpenFileDialog(holder[0], 0L, parent, nativeFilters, where, many);
            } else {
                SDLDialog.SDL_ShowSaveFileDialog(holder[0], 0L, parent, nativeFilters, where);
            }
        } catch (RuntimeException e) {
            release(holder[0], nativeFilters, strings);
            throw e;
        }
    }

    private static void release(SDL_DialogFileCallback callback, SDL_DialogFileFilter.Buffer filters,
            ObjList<ByteBuffer> strings) {
        if (callback != null) {
            callback.free();
        }
        if (filters != null) {
            filters.free();
        }
        for (ByteBuffer string : strings) {
            MemoryUtil.memFree(string);
        }
        strings.clear();
    }

    private static ObjList<Path> readPaths(long filelist) {
        ObjList<Path> paths = ObjList.create();
        if (filelist == 0L) {
            return paths;
        }
        int pointerSize = Pointer.POINTER_SIZE;
        for (int i = 0;; i++) {
            long address = MemoryUtil.memGetAddress(filelist + (long) i * pointerSize);
            if (address == 0L) {
                break;
            }
            String value = MemoryUtil.memUTF8Safe(address);
            if (value != null && !value.isEmpty()) {
                paths.add(Path.of(value));
            }
        }
        return paths;
    }

    private static void box(int flags, String title, String message) {
        SDL.check(SDLMessageBox.SDL_ShowSimpleMessageBox(flags, title == null ? "" : title,
                        message == null ? "" : message, parentHandle()),
                "SDL_ShowSimpleMessageBox");
    }

    private static long parentHandle() {
        Window window = Window.main();
        return window == null ? 0L : window.handle();
    }

    static final FileDialogs INSTANCE = new FileDialogs();

    private FileDialogs() { }

}
