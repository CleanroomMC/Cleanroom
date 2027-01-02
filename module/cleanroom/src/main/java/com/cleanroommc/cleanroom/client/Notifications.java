/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.Window;
import com.cleanroommc.cleanroom.config.ClientConfig;
import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.platformutils.Platform;

import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLVideo;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * System notifications, through each system's own command line tool so no native binding is needed.
 */
public final class Notifications {

    // Focus arrives a few frames after the window shows
    private static final long FOCUS_SETTLE_MILLIS = 1000;
    private static final long POST_TIMEOUT_SECONDS = 10;
    private static final ThreadFactory SENDERS = Thread.ofPlatform()
            .name("cleanroom-notification-", 0)
            .daemon()
            .factory();

    private Notifications() { }

    /**
     * Tells a player who switched away during the load that the game is ready.
     */
    public static void loaded() {
        if (!ClientConfig.notifyWhenLoaded) {
            return;
        }
        long millis = ManagementFactory.getRuntimeMXBean().getUptime();
        int mods = Mods.all().size();
        Thread thread = new Thread(() -> {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(FOCUS_SETTLE_MILLIS));
                    Minecraft.getMinecraft().addScheduledTask(() -> {
                        Window window = SDL.window();
                        if (window != null
                                && (SDLVideo.SDL_GetWindowFlags(window.handle()) & SDLVideo.SDL_WINDOW_INPUT_FOCUS)
                                        == 0) {
                            Duration time = Duration.ofMillis(millis);
                            send("Minecraft is ready",
                                    "Loaded " + mods + " mods in " + time.toMinutes() + "m " + time.toSecondsPart()
                                            + "s.");
                        }
                    });
                },
                "cleanroom-notification-loaded-0");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Returns at once, and posts on a thread of its own.
     */
    public static void send(String title, String body) {
        SENDERS.newThread(() -> post(title, body)).start();
    }

    private static void post(String title, String body) {
        Platform platform = Platform.current();
        List<String> command;
        if (platform.isWindows()) {
            command = windows(title, body);
        } else if (platform.isMacOS()) {
            command = List.of("osascript", "-e", "display notification " + quote(body) + " with title " + quote(title));
        } else {
            command = List.of("gdbus", "call", "--session", "--dest", "org.freedesktop.Notifications", "--object-path",
                    "/org/freedesktop/Notifications", "--method", "org.freedesktop.Notifications.Notify",
                    quote("Cleanroom"), "0", quote(""), quote(title), quote(body), "[]", "{}", "5000");
        }
        try {
            Process process = new ProcessBuilder(command)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            if (!process.waitFor(POST_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (IOException e) {
            CleanroomLog.main().debug("Could not post a notification", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * A toast needs an app registered with a Start menu shortcut, so this one shows under PowerShell's.
     */
    private static List<String> windows(String title, String body) {
        String script = String.join("\n",
                "[Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = "
                        + "WindowsRuntime] > $null",
                "$xml = "
                        + "[Windows.UI.Notifications.ToastNotificationManager]::GetTemplateContent([Windows.UI.Notifications.ToastTemplateType]::ToastText02)",
                "$text = $xml.GetElementsByTagName('text')",
                "$null = $text.Item(0).AppendChild($xml.CreateTextNode(" + powerShell(title) + "))",
                "$null = $text.Item(1).AppendChild($xml.CreateTextNode(" + powerShell(body) + "))",
                "[Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('{1AC14E77-02E7-4E5D-B744-2EB1AE5198B7}\\WindowsPowerShell\\v1.0\\powershell.exe').Show([Windows.UI.Notifications.ToastNotification]::new($xml))");
        String encoded = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
        return List.of("powershell.exe", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded);
    }

    private static String powerShell(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    /**
     * AppleScript and GVariant text both quote strings this way.
     */
    private static String quote(String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

}
