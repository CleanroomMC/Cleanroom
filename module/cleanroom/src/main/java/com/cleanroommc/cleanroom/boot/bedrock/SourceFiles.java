/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.util.ZipEntries;

import org.jspecify.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.ZipFile;

/**
 * The files of a jar, or of directories searched in order. {@link SourceIndex#files} hands out the ones the launch holds
 * open until the game exits, and only whoever {@link #open opened} a source can close it.
 */
public sealed class SourceFiles permits SourceFiles.Opened {

    /**
     * What {@link #find} returns for a file held outside the jar's index.
     */
    public static final long FOUND = Long.MAX_VALUE;

    private final List<Path> paths;
    /**
     * {@code null} for directories
     */
    private final @Nullable JarFile jar;
    /**
     * The jar's entries for lookups and reads, null when its central directory doesn't check out
     */
    private final @Nullable ZipIndex index;
    private final boolean jarClasses;
    private final CodeSource codeSource;

    private SourceFiles(List<Path> paths, @Nullable JarFile jar, @Nullable ZipIndex index, boolean jarClasses,
            CodeSource codeSource) {
        this.paths = jar == null && index == null ? normalizePaths(paths) : paths;
        this.jar = jar;
        this.index = index;
        this.jarClasses = jarClasses;
        this.codeSource = codeSource;
    }

    public static Opened open(List<Path> paths) throws IOException {
        Path path = paths.getFirst();
        CodeSource codeSource = new CodeSource(location(path), (CodeSigner[]) null);
        if (Files.isDirectory(path)) {
            return new Opened(paths, null, null, false, codeSource);
        }
        ZipIndex index = ZipIndex.open(path);
        try {
            JarFile jar = new JarFile(path.toFile(), true, ZipFile.OPEN_READ, Runtime.version());
            boolean jarClasses = index == null || index.signed() || jar.isMultiRelease();
            return new Opened(paths, jar, index, jarClasses, codeSource);
        } catch (IOException | RuntimeException e) {
            if (index != null) {
                index.close();
            }
            throw e;
        }
    }

    /**
     * Opens a resource or data pack without constructing a {@link JarFile} when {@link ZipIndex} succeeds.
     */
    public static Opened openPack(List<Path> paths) throws IOException {
        Path path = paths.getFirst();
        ZipIndex index = Files.isDirectory(path) ? null : ZipIndex.open(path);
        return index == null
                ? open(paths)
                : new Opened(paths, null, index, false, new CodeSource(location(path), (CodeSigner[]) null));
    }

    /**
     * {@code Path.toUri} escapes letters outside ASCII, and mods compare a location with a File's path.
     */
    public static URL location(Path path) throws MalformedURLException {
        return path.toFile().toURI().toURL();
    }

    /**
     * The file a code source's location names, out of the {@code jar:} form too. A folder's name can end in an
     * exclamation mark, so the jar ends at the last {@code !/}.
     */
    public static URI file(URL location) throws URISyntaxException {
        String path = location.getPath();
        int end = "jar".equals(location.getProtocol()) ? path.lastIndexOf("!/") : -1;
        return end < 0 ? location.toURI() : new URI(path.substring(0, end));
    }

    private static List<Path> normalizePaths(List<Path> paths) {
        List<Path> normalized = new ArrayList<>(paths.size());
        for (Path path : paths) {
            normalized.add(path.toAbsolutePath().normalize());
        }
        return List.copyOf(normalized);
    }

    /**
     * Whether the files are in a jar or zip, and not in directories.
     */
    public boolean archive() {
        return jar != null || index != null;
    }

    /**
     * Whether classes read through {@link JarFile}, which checks a signed jar's signers and picks a multi-release jar's
     * versions.
     */
    public boolean jarClasses() {
        return jarClasses;
    }

    /**
     * Where its classes come from, {@code file:/X.jar} for a jar.
     */
    public CodeSource codeSource() {
        return codeSource;
    }

    /**
     * {@code jar:file:/X.jar!/pkg/Name.class} for a jar's class, as LaunchWrapper gave it. Forge mods such as
     * OpenComputers look for the {@code !} to know a jar.
     */
    public CodeSource legacyCodeSource(String name) {
        return !archive() ? codeSource : new CodeSource(url(name), (CodeSigner[]) null);
    }

    public boolean has(String name) {
        if (index != null && !(jarClasses && name.endsWith(".class"))) {
            return index.has(name);
        }
        if (jar != null) {
            return jar.getJarEntry(name) != null;
        }
        return find(name, Files::isRegularFile) != null;
    }

    /**
     * @return where the jar's index holds {@code name}, {@link #FOUND} when the source holds it some other way, or -1
     *     when it doesn't
     */
    public long find(AssetName name) {
        if (index != null) {
            return index.find(name);
        }
        return has(name.toString()) ? FOUND : -1;
    }

    /**
     * The first directory holding {@code name} as {@code type} accepts it. A name that steps out of its directory
     * names nothing.
     */
    private @Nullable Path find(String name, Predicate<Path> type) {
        for (Path root : paths) {
            Path found;
            try {
                found = root.resolve(name).normalize();
            } catch (InvalidPathException ignored) {
                continue;
            }
            if (found.startsWith(root) && type.test(found)) {
                return found;
            }
        }
        return null;
    }

    /**
     * Reads what {@link #find} found.
     */
    public byte[] read(AssetName name, long found) throws IOException {
        return index != null && found != FOUND ? index.read(found, name) : read(name.toString());
    }

    /**
     * @throws IOException when the source doesn't hold {@code name}, or a jar's entry fails {@link ZipEntries#read}
     */
    public byte[] read(String name) throws IOException {
        if (index != null && !(jarClasses && name.endsWith(".class"))) {
            byte[] bytes = index.read(name);
            if (bytes != null) {
                return bytes;
            }
        } else if (jar != null) {
            JarEntry entry = jar.getJarEntry(name);
            if (entry != null) {
                return ZipEntries.read(jar, entry);
            }
        } else {
            for (Path root : paths) {
                Path file;
                try {
                    file = root.resolve(name).normalize();
                } catch (InvalidPathException ignored) {
                    continue;
                }
                if (!file.startsWith(root)) {
                    continue;
                }
                try {
                    BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class);
                    if (!attrs.isRegularFile()) {
                        continue;
                    }
                    long size = attrs.size();
                    if (size > ZipEntries.MAX_BYTES) {
                        throw new IOException(file + " holds " + size + " bytes, over the " + ZipEntries.MAX_BYTES
                                        + " byte limit");
                    }
                    return Files.readAllBytes(file);
                } catch (NoSuchFileException ignored) {
                    // Try next directory
                }
            }
        }
        throw new NoSuchFileException(name + " is gone from " + paths);
    }

    /**
     * {@link #read(String)} into the scanner's buffer where the jar's index serves the entry.
     */
    void read(String name, ClassBytesScanner into) throws IOException {
        if (index != null && !(jarClasses && name.endsWith(".class"))) {
            long at = index.find(name);
            if (at >= 0) {
                index.read(at, name, into);
                return;
            }
        }
        into.load(read(name));
    }

    /**
     * {@code codeSource} with the signers of a jar entry already {@link #read}, which Forge checks fingerprints against.
     */
    public CodeSource signed(CodeSource codeSource, String name) {
        JarEntry entry = jar == null ? null : jar.getJarEntry(name);
        CodeSigner[] signers = entry == null ? null : entry.getCodeSigners();
        return signers == null ? codeSource : new CodeSource(codeSource.getLocation(), signers);
    }

    /**
     * @return null when a directory source doesn't hold {@code name}
     */
    public @Nullable URL url(String name) {
        try {
            if (archive()) {
                // This constructor quotes the characters an entry name can hold and a URL can't, such as a space, % or #
                String clean = name.startsWith("/") ? name.substring(1) : name;
                String entry = new URI(null, null, "/" + clean, null).getRawPath();
                return URI.create("jar:" + location(paths.getFirst()) + "!" + entry).toURL();
            }
            Path file = find(name, Files::isRegularFile);
            if (file == null) {
                file = find(name, Files::isDirectory);
            }
            return file == null ? null : location(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * Files their opener closes.
     */
    public static final class Opened extends SourceFiles implements Closeable {

        private Opened(List<Path> paths, @Nullable JarFile jar, @Nullable ZipIndex index, boolean jarClasses,
                CodeSource codeSource) {
            super(paths, jar, index, jarClasses, codeSource);
        }

        @Override
        public void close() throws IOException {
            SourceFiles files = this;
            try (JarFile _ = files.jar) {
                if (files.index != null) {
                    files.index.close();
                }
            }
        }

    }

}
