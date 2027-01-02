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

import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.splash.renderer.SplashLayout;
import com.cleanroommc.cleanroom.splash.renderer.SplashPalette;
import com.cleanroommc.cleanroom.splash.renderer.SwingSplashRenderer;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.common.base.Preconditions;
import com.google.common.util.concurrent.Uninterruptibles;
import org.jspecify.annotations.Nullable;

import java.awt.Frame;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.imageio.ImageIO;
import javax.swing.JDialog;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;

/**
 * The Swing helper process, driven from a thread of its own until the splash closes.
 */
final class SwingSplashScreen implements Splash.Renderer {

    private static final String WINDOW_TITLE = "Cleanroom Minecraft";
    private static final String ICON = "assets/cleanroom/icon.png";
    private static final int HELPER_STOP_TIMEOUT_SECOND = 2;

    private final SplashScreenContainer screen;
    private final Thread thread;

    SwingSplashScreen(SplashScreenContainer screen, int @Nullable [] remembered) {
        this.screen = screen;
        thread = new Thread(() -> {
                    try {
                        new HelperProcess(screen::isRunning, screen::nextFrame, remembered).run();
                    } catch (Throwable failure) {
                        CleanroomLog.splash().warn("Splash unavailable. Continue normal startup.", failure);
                    }
                },
                "cleanroom-splash-renderer-0");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public boolean frame() {
        return false;
    }

    @Override
    public boolean report(List<String> problems, boolean restartable) {
        return false;
    }

    @Override
    public void crash(String description, String report, @Nullable Path file) { }

    @Override
    public void bootFinished() { }

    @Override
    public boolean inWindow() {
        return false;
    }

    @Override
    public void resume() { }

    @Override
    public void pause() { }

    @Override
    public boolean handOver(Splash.LoadingScreen screen) {
        return false;
    }

    @Override
    public void close() {
        screen.stop();
        Uninterruptibles.joinUninterruptibly(thread, SplashScreenContainer.THREAD_STOP_TIMEOUT);
        if (thread.isAlive()) {
            CleanroomLog.splash()
                    .warn("Splash renderer did not stop within {} seconds.",
                            SplashScreenContainer.THREAD_STOP_TIMEOUT.toSeconds());
        }
    }

    static final class Protocol {

        private static final int STATE = 1;
        private static final int CLOSE = 2;
        private static final int READY = 3;

        private Protocol() { }

        static void writeState(DataOutputStream output, SplashState state) throws IOException {
            output.writeByte(STATE);
            output.writeUTF(state.title());
            output.writeUTF(state.message());
            output.writeUTF(state.details());
            output.writeUTF(state.secondary());
            output.writeFloat(state.progress());
            output.writeBoolean(state.booted());
            output.writeBoolean(state.taskbar());
            output.writeLong(state.usage().memoryUsed());
            output.writeLong(state.usage().memoryCommitted());
            output.writeLong(state.usage().memoryMax());
            output.writeFloat(state.usage().cpu());
            output.flush();
        }

        @Nullable
        static SplashState readState(DataInputStream input) throws IOException {
            int command;
            try {
                command = input.readUnsignedByte();
            } catch (IOException ignored) {
                return null;
            }
            if (command == CLOSE) {
                return null;
            }
            if (command != STATE) {
                throw new IOException("Invalid splash command: " + command);
            }
            return new SplashState(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(),
                    input.readFloat(), input.readBoolean(), input.readBoolean(), new SplashState.Usage(input.readLong(),
                            input.readLong(), input.readLong(), input.readFloat()));
        }

        static void close(DataOutputStream output) throws IOException {
            output.writeByte(CLOSE);
            output.flush();
        }

        static void ready(DataOutputStream output) throws IOException {
            output.writeByte(READY);
            output.flush();
        }

    }

    private record HelperProcess(BooleanSupplier running, Supplier<SplashState> state, int @Nullable [] remembered) {

        private static void writeHelperClass(JarOutputStream output, Class<?> type, Set<String> entries)
                throws IOException {
            String resource = type.getName().replace('.', '/') + ".class";
            if (!entries.add(resource)) {
                return;
            }

            try (InputStream input = SwingSplashScreen.class.getResourceAsStream("/" + resource)) {
                Preconditions.checkNotNull(input, "Missing Swing splash class: %s", type.getName());
                output.putNextEntry(new JarEntry(resource));
                input.transferTo(output);
                output.closeEntry();
            }

            for (Class<?> nested : type.getDeclaredClasses()) {
                writeHelperClass(output, nested, entries);
            }
        }

        private static void stopHelper(Process helper) {
            boolean interrupted = false;
            try {
                if (!helper.waitFor(HELPER_STOP_TIMEOUT_SECOND, TimeUnit.SECONDS)) {
                    helper.destroy();
                    helper.waitFor(HELPER_STOP_TIMEOUT_SECOND, TimeUnit.SECONDS);
                }
            } catch (InterruptedException ignored) {
                interrupted = true;
            } finally {
                if (helper.isAlive()) {
                    helper.destroyForcibly();
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HELPER_STOP_TIMEOUT_SECOND);
                    while (helper.isAlive()) {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) {
                            break;
                        }
                        try {
                            helper.waitFor(remaining, TimeUnit.NANOSECONDS);
                        } catch (InterruptedException ignored) {
                            interrupted = true;
                        }
                    }
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private void run() throws IOException {
            String renderer = Helper.class.getName();
            String windowTitle = WINDOW_TITLE;
            Path helperJar = Files.createTempFile("cleanroom-splash-", ".jar");
            Process helper = null;

            try {
                try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(helperJar))) {
                    Set<String> entries = new HashSet<>();
                    for (Class<?> type : List.of(Protocol.class, Helper.class, SplashState.class,
                            SwingSplashRenderer.class, SplashLayout.class, SplashPalette.class)) {
                        writeHelperClass(output, type, entries);
                    }
                    try (InputStream icon = SwingSplashScreen.class.getResourceAsStream("/" + ICON)) {
                        if (icon != null) {
                            output.putNextEntry(new JarEntry(ICON));
                            icon.transferTo(output);
                            output.closeEntry();
                        }
                    }
                }

                boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
                Path java = Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java");

                List<String> command = new ArrayList<>(List.of(java.toString(), "-Dapple.awt.UIElement=true", "-cp",
                        helperJar.toString(), renderer, Long.toString(ProcessHandle.current().pid()), windowTitle));
                if (remembered != null) {
                    command.add(Integer.toString(remembered[0]));
                    command.add(Integer.toString(remembered[1]));
                }
                ProcessBuilder builder = new ProcessBuilder(command);

                builder.environment().remove("JDK_JAVA_OPTIONS");
                builder.environment().remove("JAVA_TOOL_OPTIONS");
                builder.environment().remove("_JAVA_OPTIONS");
                builder.redirectError(ProcessBuilder.Redirect.INHERIT);

                helper = builder.start();

                try (DataOutputStream commands = new DataOutputStream(
                        new BufferedOutputStream(helper.getOutputStream())); DataInputStream replies = new DataInputStream(
                        new BufferedInputStream(helper.getInputStream()))) {

                    SplashState previous = null;

                    while (running.getAsBoolean()) {
                        SplashState current = state.get();
                        boolean alive = helper.isAlive();

                        if (alive && current != previous) {
                            Protocol.writeState(commands, current);
                            previous = current;
                        }

                        if (replies.available() > 0) {
                            int reply = replies.readUnsignedByte();
                            if (reply != Protocol.READY) {
                                throw new IOException("Invalid splash reply: " + reply);
                            }
                            CleanroomLog.splash().info("Splash Screen Backend: Swing");
                            NiriWindowPlacement.centerWindowOnNiri(windowTitle, null);
                        }

                        if (!alive) {
                            CleanroomLog.splash().warn("Swing splash helper exited with code {}.", helper.exitValue());
                            break;
                        }

                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
                    }

                    if (helper.isAlive()) {
                        Protocol.close(commands);
                    }
                }
            } finally {
                try {
                    if (helper != null) {
                        stopHelper(helper);
                    }
                } finally {
                    Files.deleteIfExists(helperJar);
                }
            }
        }

    }

    /**
     * Entry point in the helper JVM.
     */
    public static final class Helper {

        private static final int TARGET_FRAME_RATE = 30;
        private static final DataOutputStream REPLIES = new DataOutputStream(System.out);

        private final SwingSplashRenderer renderer;

        private @Nullable JDialog window;
        private @Nullable Timer timer;

        private Helper(SplashPalette palette) {
            renderer = new SwingSplashRenderer(Helper::signalStartupReady, palette);
        }

        public static void main(String[] args) {
            try {
                ProcessHandle parent = ProcessHandle.of(Long.parseLong(args[0])).orElse(null);
                if (parent == null) {
                    return;
                }

                parent.onExit().thenRun(() -> System.exit(0));

                try (DataInputStream commands = new DataInputStream(new BufferedInputStream(System.in))) {
                    SplashState initial = Protocol.readState(commands);
                    if (initial == null) {
                        return;
                    }

                    SplashPalette palette = SplashPalette.of(systemDark());
                    int[] remembered = args.length < 4
                            ? null
                            : new int[] { Integer.parseInt(args[2]), Integer.parseInt(args[3]) };
                    Helper[] screen = new Helper[1];
                    SwingUtilities.invokeAndWait(() -> {
                        Helper helper = new Helper(palette);
                        screen[0] = helper;
                        helper.renderer.update(initial);
                        helper.open(args[1], remembered);
                    });

                    Helper helper = screen[0];

                    SplashState state;
                    while ((state = Protocol.readState(commands)) != null) {
                        SplashState update = state;
                        SwingUtilities.invokeLater(() -> {
                            // Minecraft's load can take minutes, so the splash stops covering other windows
                            if (update.booted() && helper.window != null) {
                                helper.window.setAlwaysOnTop(false);
                            }
                            helper.renderer.update(update);
                        });
                    }

                    SwingUtilities.invokeLater(helper::close);
                }
            } catch (Throwable failure) {
                failure.printStackTrace(System.err);
                System.exit(1);
            }
        }

        /**
         * AWT has no theme query, so this asks each system's own setting and stays dark when it can't tell.
         */
        private static boolean systemDark() {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            if (os.startsWith("mac")) {
                // The key only exists in dark mode
                String style = query("defaults", "read", "-g", "AppleInterfaceStyle");
                return style != null && style.contains("Dark");
            }
            if (os.startsWith("windows")) {
                String light = query("reg", "query",
                        "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v",
                        "AppsUseLightTheme");
                return light == null || !light.contains("0x1");
            }
            // 2 is the portal's light preference
            String scheme = query("gdbus", "call", "--session", "--dest", "org.freedesktop.portal.Desktop",
                    "--object-path", "/org/freedesktop/portal/desktop", "--method",
                    "org.freedesktop.portal.Settings.ReadOne", "org.freedesktop.appearance", "color-scheme");
            return scheme == null || !scheme.contains("uint32 2");
        }

        private static @Nullable String query(String... command) {
            Process process = null;
            try {
                process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0) {
                    return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                }
            } catch (IOException ignored) {
                // The system lacks the command
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                if (process != null && process.isAlive()) {
                    process.destroyForcibly();
                }
            }
            return null;
        }

        private static void signalStartupReady() {
            try {
                Protocol.ready(REPLIES);
            } catch (IOException failure) {
                failure.printStackTrace(System.err);
                System.exit(1);
            }
        }

        private void open(String windowTitle, int @Nullable [] remembered) {
            GraphicsConfiguration configuration = GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getDefaultScreenDevice()
                    .getDefaultConfiguration();
            if (remembered != null) {
                for (GraphicsDevice device : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                    if (device.getDefaultConfiguration().getBounds().contains(remembered[0], remembered[1])) {
                        configuration = device.getDefaultConfiguration();
                        break;
                    }
                }
            }
            Rectangle bounds = configuration.getBounds();
            float scale = Math.min((float) bounds.width / SplashLayout.WIDTH,
                            (float) bounds.height / SplashLayout.HEIGHT)
                    * SplashLayout.SCREEN_PERCENTAGE;
            int width = Math.max(1, Math.round(SplashLayout.WIDTH * scale));
            int height = Math.max(1, Math.round(SplashLayout.HEIGHT * scale));

            window = new JDialog((Frame) null, windowTitle, false, configuration);
            window.setType(Window.Type.UTILITY);
            window.setUndecorated(true);
            window.setResizable(false);
            window.setFocusableWindowState(false);
            window.setAutoRequestFocus(false);
            window.setAlwaysOnTop(true);
            window.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            URL icon = Helper.class.getResource("/" + ICON);
            if (icon != null) {
                try {
                    window.setIconImage(ImageIO.read(icon));
                } catch (IOException failure) {
                    System.err.println("Could not load the splash's icon.");
                    failure.printStackTrace(System.err);
                }
            }
            window.setContentPane(renderer);
            window.setSize(width, height);
            window.setLocation(bounds.x + (bounds.width - width) / 2, bounds.y + (bounds.height - height) / 2);
            window.setVisible(true);

            timer = new Timer(1000 / TARGET_FRAME_RATE, _ -> {
                if (!window.isDisplayable()) {
                    close();
                    return;
                }
                renderer.repaint();
            });

            timer.start();
        }

        private void close() {
            if (timer != null) {
                timer.stop();
            }
            if (window != null) {
                window.dispose();
            }
            System.exit(0);
        }

    }

}
