/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.boot.bedrock.AssetName;
import com.cleanroommc.cleanroom.boot.bedrock.NamePool;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceFiles;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.util.ZipEntries;

import org.jspecify.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The files behind a stratum, a zip or directories, listed from Bedrock's inventory and read through its handle.
 * <p>
 * Names are relative to the source root and separated by {@code /}.
 * A source Bedrock scanned shares the index's handle for the run, so its listing is fixed at launch. Any other path,
 * such as a world or resource pack, is scanned when opened. Its files close once the opener and every borrowed view
 * have closed.
 */
public abstract sealed class StratumIndex implements Closeable {

    private static final String ASSETS = "assets/";

    private StratumIndex() { }

    public static StratumIndex open(Path path) throws IOException {
        return open(path, false, false);
    }

    private static StratumIndex open(Path path, boolean relist, boolean pack) throws IOException {
        SourceIndex index = SourceIndex.current();
        SourceScan scan = index == null ? null : index.source(path);
        Source source = new Source(path, Source.Origin.PACK);
        if (scan != null) {
            Source scanned = scan.source();
            if (!relist || !Files.isDirectory(scanned.path())) {
                return new Scanned(scan, index.files(scan), null, false);
            }
            source = new Source(scanned.path(), scanned.rest(), Source.Origin.PACK, null, null);
        }
        return scan(source, false, pack);
    }

    /**
     * Opens a pack, which may close while a lookup still reads it.
     *
     * @param relist whether a scanned source of directories, such as a dev source set, is listed again
     */
    public static StratumIndex openPack(Path path, boolean relist) throws IOException {
        return open(path, relist, true);
    }

    /**
     * Opens a directory whose namespaces sit at its root, so {@code assets/<ns>/<path>} names {@code <ns>/<path>} on
     * disk. Files directly under its root keep their names.
     */
    public static StratumIndex mounted(Path directory) throws IOException {
        return scan(new Source(directory, Source.Origin.PACK), true, true);
    }

    /**
     * A source whose files sit wherever {@code files} says, as the launcher's asset index does. Its files are never
     * closed.
     *
     * @param path  what the source is known by
     * @param files each file's name to its path on disk
     */
    public static StratumIndex indexed(Path path, Map<String, Path> files) {
        TreeMap<String, Path> sorted = new TreeMap<>(files);
        return new Indexed(path, NamePool.of(sorted.keySet()), sorted.values().toArray(Path[]::new));
    }

    private static StratumIndex scan(Source source, boolean mounted, boolean pack) throws IOException {
        SourceScan scan = SourceScan.of(source);
        SourceFiles files = pack
                ? SourceFiles.openPack(scan.source().paths())
                : SourceFiles.open(scan.source().paths());
        return new Scanned(scan, files, new AtomicInteger(1), mounted);
    }

    /**
     * A view of the same files, which stay open until this view closes too.
     *
     * @throws IllegalStateException if the last view has already closed
     */
    public abstract StratumIndex borrow();

    public boolean mounted() {
        return false;
    }

    public abstract Path path();

    /**
     * Sorted names of the directories directly under {@code dir}.
     */
    public abstract List<String> directories(String dir);

    /**
     * Sorted names of every file under {@code prefix}, which ends with {@code /}.
     */
    public abstract List<String> files(String prefix);

    public abstract boolean has(String name);

    /**
     * Reads one file, bounded by {@code cleanroom.archive.maxEntryBytes}.
     *
     * @throws IOException if there is no such file
     */
    public abstract byte[] read(String name) throws IOException;

    /**
     * {@link #read}, from a fresh copy of the source once the last view has closed.
     */
    public abstract byte[] readEvenIfClosed(String name) throws IOException;

    /**
     * @param found what {@link #find} returned for {@code name}
     */
    public byte[] readEvenIfClosed(AssetName name, long found) throws IOException {
        return readEvenIfClosed(name.toString());
    }

    public long find(AssetName name) {
        return has(name.toString()) ? SourceFiles.FOUND : -1;
    }

    private static final class Scanned extends StratumIndex {

        private final SourceScan scan;
        private final SourceFiles files;
        private final @Nullable AtomicInteger holders;
        private final boolean mounted;
        private final AtomicBoolean closed = new AtomicBoolean();

        Scanned(SourceScan scan, SourceFiles files, @Nullable AtomicInteger holders, boolean mounted) {
            this.scan = scan;
            this.files = files;
            this.holders = holders;
            this.mounted = mounted;
        }

        @Override
        public StratumIndex borrow() {
            if (holders != null && holders.getAndUpdate(count -> count == 0 ? 0 : count + 1) == 0) {
                throw new IllegalStateException("Source files are closed: " + scan.source());
            }
            return new Scanned(scan, files, holders, mounted);
        }

        @Override
        public boolean mounted() {
            return mounted;
        }

        @Override
        public Path path() {
            return scan.source().path();
        }

        @Override
        public List<String> directories(String dir) {
            if (!mounted) {
                return scan.directories(dir);
            }
            if (dir.equals("assets")) {
                return scan.directories("");
            }
            return dir.startsWith(ASSETS) ? scan.directories(dir.substring(ASSETS.length())) : List.of();
        }

        @Override
        public List<String> files(String prefix) {
            if (!mounted) {
                return scan.files(prefix);
            }
            if (!prefix.startsWith(ASSETS) || prefix.length() == ASSETS.length()) {
                return List.of();
            }
            return scan.files(prefix.substring(ASSETS.length())).stream().map(name -> ASSETS + name).toList();
        }

        @Override
        public boolean has(String name) {
            String local = local(name);
            return local != null && (files.archive() ? files.has(local) : scan.has(local));
        }

        @Override
        public byte[] read(String name) throws IOException {
            return files.read(disk(name));
        }

        @Override
        public byte[] readEvenIfClosed(String name) throws IOException {
            String disk = disk(name);
            try {
                return files.read(disk);
            } catch (IllegalStateException closed) {
                try (SourceFiles.Opened reopened = SourceFiles.openPack(scan.source().paths())) {
                    return reopened.read(disk);
                }
            }
        }

        @Override
        public byte[] readEvenIfClosed(AssetName name, long found) throws IOException {
            if (mounted) {
                return super.readEvenIfClosed(name, found);
            }
            try {
                return files.read(name, found);
            } catch (IllegalStateException closed) {
                return readEvenIfClosed(name.toString());
            }
        }

        @Override
        public void close() throws IOException {
            if (holders != null
                    && closed.compareAndSet(false, true)
                    && holders.decrementAndGet() == 0
                    && files instanceof SourceFiles.Opened opened) {
                opened.close();
            }
        }

        @Override
        public String toString() {
            return scan.source().toString();
        }

        @Override
        public long find(AssetName name) {
            return files.archive() ? files.find(name) : super.find(name);
        }

        private @Nullable String local(String name) {
            if (!mounted) {
                return name;
            }
            if (name.startsWith(ASSETS)) {
                return name.substring(ASSETS.length());
            }
            return name.indexOf('/') < 0 ? name : null;
        }

        private String disk(String name) throws NoSuchFileException {
            String local = local(name);
            if (local == null) {
                throw new NoSuchFileException(name + " is outside " + scan.source());
            }
            return local;
        }

    }

    private static final class Indexed extends StratumIndex {

        private final Path path;
        private final NamePool names;
        private final Path[] paths;

        Indexed(Path path, NamePool names, Path[] paths) {
            this.path = path;
            this.names = names;
            this.paths = paths;
        }

        @Override
        public StratumIndex borrow() {
            return this;
        }

        @Override
        public Path path() {
            return path;
        }

        @Override
        public List<String> directories(String dir) {
            return names.directories(dir);
        }

        @Override
        public List<String> files(String prefix) {
            return names.under(prefix);
        }

        @Override
        public boolean has(String name) {
            return names.contains(name);
        }

        @Override
        public byte[] read(String name) throws IOException {
            int index = names.indexOf(name);
            if (index < 0) {
                throw new NoSuchFileException(name + " is outside " + path);
            }
            Path file = paths[index];
            long size = Files.size(file);
            if (size > ZipEntries.MAX_BYTES) {
                throw new IOException("Asset " + name + " is " + size + " bytes, over " + ZipEntries.MAX_BYTES);
            }
            return Files.readAllBytes(file);
        }

        @Override
        public byte[] readEvenIfClosed(String name) throws IOException {
            return read(name);
        }

        @Override
        public void close() { }

        @Override
        public String toString() {
            return path.toString();
        }

    }

}
