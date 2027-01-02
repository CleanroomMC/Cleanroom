/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.client.sdl.FileDialogs;
import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.video.Display;
import com.cleanroommc.vectra.api.list.objs.ObjList;
import zone.rong.imaginebreaker.Index;

import org.lwjgl.sdl.SDLKeycode;

import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Image;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.ClipboardOwner;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.swing.Icon;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.filechooser.FileFilter;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Call targets for AWT and Swing calls that throw {@link java.awt.HeadlessException} on the client
 * where SDL owns the window. {@link JavaCompatibilityModule} only redirects them on the client.
 */
@SuppressWarnings("unused")
public final class AwtHooks {

    private static final Clipboard CLIPBOARD = new SdlClipboard();
    private static final Desktop DESKTOP = Index.get().allocate(Desktop.class);

    private AwtHooks() { }

    public static Clipboard getSystemClipboard(Toolkit toolkit) {
        return CLIPBOARD;
    }

    public static Dimension getScreenSize(Toolkit toolkit) {
        Display.Bounds bounds = SDL.displays().primary().bounds();
        return new Dimension(bounds.width(), bounds.height());
    }

    /**
     * The primary display's, since a configuration can only come from AWT's screen devices, which don't exist headless.
     */
    public static Insets getScreenInsets(Toolkit toolkit, GraphicsConfiguration configuration) {
        Display display = SDL.displays().primary();
        Display.Bounds all = display.bounds();
        Display.Bounds usable = display.usableBounds();
        return new Insets(usable.y() - all.y(), usable.x() - all.x(),
                all.y() + all.height() - usable.y() - usable.height(),
                all.x() + all.width() - usable.x() - usable.width());
    }

    public static int getScreenResolution(Toolkit toolkit) {
        return Math.round(96 * SDL.displays().primary().contentScale());
    }

    public static boolean getLockingKeyState(Toolkit toolkit, int keyCode) {
        int mask = switch (keyCode) {
            case KeyEvent.VK_CAPS_LOCK -> SDLKeycode.SDL_KMOD_CAPS;
            case KeyEvent.VK_NUM_LOCK -> SDLKeycode.SDL_KMOD_NUM;
            case KeyEvent.VK_SCROLL_LOCK -> SDLKeycode.SDL_KMOD_SCROLL;
            case KeyEvent.VK_KANA_LOCK -> throw new UnsupportedOperationException("SDL doesn't report the kana lock");
            default -> throw new IllegalArgumentException("Not a locking key: " + keyCode);
        };
        return SDL.keyboard().mods().has(mask);
    }

    public static boolean isDesktopSupported() {
        return true;
    }

    /**
     * An uninitialised {@link Desktop}, which only works through the methods redirected here.
     */
    public static Desktop getDesktop() {
        return DESKTOP;
    }

    public static boolean isSupported(Desktop desktop, Desktop.Action action) {
        return switch (action) {
            case BROWSE, OPEN, EDIT, MAIL, BROWSE_FILE_DIR -> true;
            default -> false;
        };
    }

    public static void browse(Desktop desktop, URI uri) throws IOException {
        open(uri.toString());
    }

    public static void open(Desktop desktop, File file) throws IOException {
        open(file.toPath().toAbsolutePath().toUri().toString());
    }

    private static void open(String url) throws IOException {
        try {
            SDL.desktop().open(url);
        } catch (RuntimeException e) {
            throw new IOException("Failed to open " + url, e);
        }
    }

    public static void edit(Desktop desktop, File file) throws IOException {
        open(desktop, file);
    }

    public static void mail(Desktop desktop) throws IOException {
        open("mailto:");
    }

    public static void mail(Desktop desktop, URI uri) throws IOException {
        open(uri.toString());
    }

    public static void browseFileDirectory(Desktop desktop, File file) throws IOException {
        open(desktop, file.getAbsoluteFile().getParentFile());
    }

    public static void showMessageDialog(Component parent, Object message) {
        showMessageDialog(parent, message, "Message", JOptionPane.INFORMATION_MESSAGE);
    }

    public static void showMessageDialog(Component parent, Object message, String title, int messageType) {
        String text = text(message);
        switch (messageType) {
            case JOptionPane.ERROR_MESSAGE -> SDL.dialogs().error(title, text);
            case JOptionPane.WARNING_MESSAGE -> SDL.dialogs().warn(title, text);
            default -> SDL.dialogs().info(title, text);
        }
    }

    public static void showMessageDialog(Component parent, Object message, String title, int messageType, Icon icon) {
        showMessageDialog(parent, message, title, messageType);
    }

    public static int showConfirmDialog(Component parent, Object message) {
        return showConfirmDialog(parent, message, "Select an Option", JOptionPane.YES_NO_CANCEL_OPTION);
    }

    public static int showConfirmDialog(Component parent, Object message, String title, int optionType) {
        return showOptionDialog(parent, message, title, optionType, JOptionPane.QUESTION_MESSAGE, null, null, null);
    }

    public static int showConfirmDialog(Component parent, Object message, String title, int optionType,
            int messageType) {
        return showOptionDialog(parent, message, title, optionType, messageType, null, null, null);
    }

    public static int showConfirmDialog(Component parent, Object message, String title, int optionType, int messageType,
            Icon icon) {
        return showOptionDialog(parent, message, title, optionType, messageType, icon, null, null);
    }

    /**
     * @return the index of the chosen option, or with no options the {@code JOptionPane} constant of the button
     */
    public static int showOptionDialog(Component parent, Object message, String title, int optionType, int messageType,
            Icon icon, Object[] options, Object initialValue) {
        FileDialogs.Button[] buttons;
        if (options != null && options.length > 0) {
            buttons = new FileDialogs.Button[options.length];
            for (int i = 0; i < options.length; i++) {
                buttons[i] = new FileDialogs.Button(i, String.valueOf(options[i]), options[i] == initialValue, false);
            }
        } else {
            buttons = switch (optionType) {
                case JOptionPane.YES_NO_OPTION ->
                        new FileDialogs.Button[] {
                                new FileDialogs.Button(JOptionPane.YES_OPTION, "Yes", true, false),
                                new FileDialogs.Button(JOptionPane.NO_OPTION, "No")
                        };
                case JOptionPane.YES_NO_CANCEL_OPTION ->
                        new FileDialogs.Button[] {
                                new FileDialogs.Button(JOptionPane.YES_OPTION, "Yes", true, false),
                                new FileDialogs.Button(JOptionPane.NO_OPTION, "No"), new FileDialogs.Button(
                                        JOptionPane.CANCEL_OPTION, "Cancel", false, true)
                        };
                case JOptionPane.OK_CANCEL_OPTION ->
                        new FileDialogs.Button[] {
                                new FileDialogs.Button(JOptionPane.OK_OPTION, "OK", true, false),
                                new FileDialogs.Button(JOptionPane.CANCEL_OPTION, "Cancel", false, true)
                        };
                default -> new FileDialogs.Button[] { new FileDialogs.Button(JOptionPane.OK_OPTION, "OK", true, true) };
            };
        }
        return SDL.dialogs().ask(title, text(message), buttons);
    }

    public static int showOpenDialog(JFileChooser chooser, Component parent) {
        return show(chooser, false);
    }

    public static int showSaveDialog(JFileChooser chooser, Component parent) {
        return show(chooser, true);
    }

    public static int showDialog(JFileChooser chooser, Component parent, String approveText) {
        return show(chooser, chooser.getDialogType() == JFileChooser.SAVE_DIALOG);
    }

    /**
     * SDL can't pick files and folders in one dialog, so {@code FILES_AND_DIRECTORIES} picks files.
     */
    private static int show(JFileChooser chooser, boolean save) {
        File directory = chooser.getCurrentDirectory();
        String location = directory == null ? null : directory.getAbsolutePath();
        boolean many = chooser.isMultiSelectionEnabled();
        ObjList<Path> chosen;
        if (save) {
            File selected = chooser.getSelectedFile();
            chosen = SDL.dialogs()
                    .saveFileAndWait(filters(chooser), selected == null ? location : selected.getAbsolutePath());
        } else if (chooser.getFileSelectionMode() == JFileChooser.DIRECTORIES_ONLY) {
            chosen = SDL.dialogs().openFolderAndWait(many, location);
        } else {
            chosen = SDL.dialogs().openFileAndWait(filters(chooser), many, location);
        }
        if (chosen.isEmpty()) {
            return JFileChooser.CANCEL_OPTION;
        }
        File[] files = chosen.stream().map(Path::toFile).toArray(File[]::new);
        if (many) {
            chooser.setSelectedFiles(files);
        }
        chooser.setSelectedFile(files[0]);
        return JFileChooser.APPROVE_OPTION;
    }

    /**
     * The selected filter goes first. A filter with its own {@code accept} has no pattern SDL can use, so it is left
     * out.
     */
    private static ObjList<FileDialogs.Filter> filters(JFileChooser chooser) {
        Set<FileFilter> swing = new LinkedHashSet<>();
        swing.add(chooser.getFileFilter());
        swing.addAll(List.of(chooser.getChoosableFileFilters()));
        ObjList<FileDialogs.Filter> filters = ObjList.create();
        for (FileFilter filter : swing) {
            if (filter instanceof FileNameExtensionFilter extensions) {
                filters.add(new FileDialogs.Filter(filter.getDescription(), String.join(";",
                                extensions.getExtensions())));
            } else if (filter != null && filter == chooser.getAcceptAllFileFilter()) {
                filters.add(new FileDialogs.Filter(filter.getDescription(), "*"));
            }
        }
        return filters;
    }

    /**
     * Swing renders a message that starts with {@code <html>} as HTML, which a native box shows as raw tags.
     */
    private static String text(Object message) {
        String text = String.valueOf(message);
        if (text.regionMatches(true, 0, "<html>", 0, 6)) {
            text = text.replaceAll("(?i)<br\\s*/?>", "\n").replaceAll("<[^>]*>", "");
        }
        return text;
    }

    private static final class SdlClipboard extends Clipboard {

        private static final Transferable EMPTY = new Transferable() {

            @Override
            public DataFlavor[] getTransferDataFlavors() {
                return new DataFlavor[0];
            }

            @Override
            public boolean isDataFlavorSupported(DataFlavor flavor) {
                return false;
            }

            @Override
            public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
                throw new UnsupportedFlavorException(flavor);
            }

        };

        SdlClipboard() {
            super("System");
        }

        private static BufferedImage buffered(Image image) {
            if (image instanceof BufferedImage buffered) {
                return buffered;
            }
            BufferedImage buffered = new BufferedImage(image.getWidth(null), image.getHeight(null),
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = buffered.createGraphics();
            graphics.drawImage(image, 0, 0, null);
            graphics.dispose();
            return buffered;
        }

        @Override
        public Transferable getContents(Object requestor) {
            return SDL.clipboard().hasText() ? new StringSelection(SDL.clipboard().text()) : EMPTY;
        }

        @Override
        public void setContents(Transferable contents, ClipboardOwner owner) {
            try {
                if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                    SDL.clipboard().text((String) contents.getTransferData(DataFlavor.stringFlavor));
                } else if (contents.isDataFlavorSupported(DataFlavor.imageFlavor)) {
                    SDL.clipboard().image(buffered((Image) contents.getTransferData(DataFlavor.imageFlavor)));
                }
            } catch (UnsupportedFlavorException | IOException e) {
                throw new IllegalStateException("Failed to read clipboard contents", e);
            }
        }

    }

}
