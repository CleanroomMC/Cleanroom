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

import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Centers a floating splash window under the Niri Wayland compositor when {@code NIRI_SOCKET} is set.
 */
final class NiriWindowPlacement {

    private static final ThreadFactory READERS = Thread.ofVirtual().name("cleanroom-splash-niri-reader-", 0).factory();

    private NiriWindowPlacement() { }

    /**
     * @param pid the process that owns the window, or null for an X11 window, which niri reports under the PID of
     *            xwayland-satellite
     * @return false when the window isn't up yet or could not be centered, so another try may work
     */
    static boolean centerWindowOnNiri(String windowTitle, @Nullable Long pid) {
        if (System.getenv("NIRI_SOCKET") == null) {
            return true;
        }

        try {
            JsonElement windows = niriMessage("windows");
            if (windows == null) {
                return false;
            }

            JsonObject splash = null;
            for (JsonElement element : windows.getAsJsonArray()) {
                JsonObject window = element.getAsJsonObject();
                JsonElement title = window.get("title");
                if (title != null
                        && title.isJsonPrimitive()
                        && windowTitle.equals(title.getAsString())
                        && (pid == null
                                || window.get("pid") instanceof JsonPrimitive windowPid
                                        && windowPid.getAsLong() == pid)) {
                    if (splash != null) {
                        return false;
                    }

                    splash = window;
                }
            }

            if (splash == null) {
                return false;
            }
            if (!splash.get("is_floating").getAsBoolean()) {
                return true;
            }

            JsonElement workspaces = niriMessage("workspaces");
            JsonElement outputs = niriMessage("outputs");
            if (workspaces == null || outputs == null) {
                return false;
            }

            for (JsonElement element : workspaces.getAsJsonArray()) {
                JsonObject workspace = element.getAsJsonObject();
                if (!workspace.get("id").equals(splash.get("workspace_id")) || workspace.get("output").isJsonNull()) {
                    continue;
                }

                JsonObject output = outputs.getAsJsonObject().getAsJsonObject(workspace.get("output").getAsString());
                JsonObject logical = output.getAsJsonObject("logical");
                JsonObject layout = splash.getAsJsonObject("layout");
                var size = layout.getAsJsonArray("tile_size");
                var position = layout.getAsJsonArray("tile_pos_in_workspace_view");
                double x = (logical.get("width").getAsDouble() - size.get(0).getAsDouble()) / 2;
                double y = (logical.get("height").getAsDouble() - size.get(1).getAsDouble()) / 2;

                niriMessage("action", "move-floating-window", "--id", splash.get("id").getAsString(),
                        "--x=" + String.format(Locale.ROOT, "%+.3f", x - position.get(0).getAsDouble()),
                        "--y=" + String.format(Locale.ROOT, "%+.3f", y - position.get(1).getAsDouble()));

                return true;
            }
        } catch (RuntimeException failure) {
            CleanroomLog.splash().debug("Could not center splash through niri.", failure);
        }
        return false;
    }

    private static @Nullable JsonElement niriMessage(String... arguments) {
        List<String> command = new ArrayList<>(List.of("niri", "msg", "--json"));
        command.addAll(List.of(arguments));

        Process message = null;
        try {
            message = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            // `niri` waits for a reader once its answer fills the pipe
            InputStream input = message.getInputStream();
            CompletableFuture<byte[]> answer = new CompletableFuture<>();
            READERS.newThread(() -> {
                try (input) {
                    answer.complete(input.readAllBytes());
                } catch (IOException e) {
                    answer.completeExceptionally(e);
                }
            }).start();
            byte[] json = answer.get(1, TimeUnit.SECONDS);
            if (message.waitFor(1, TimeUnit.SECONDS) && message.exitValue() == 0) {
                return JsonParser.parseString(new String(json, StandardCharsets.UTF_8));
            }
        } catch (IOException | ExecutionException | TimeoutException | RuntimeException failure) {
            CleanroomLog.splash().debug("Could not communicate with niri for splash positioning.", failure);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            if (message != null && message.isAlive()) {
                message.destroyForcibly();
            }
        }
        return null;
    }

}
