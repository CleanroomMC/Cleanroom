/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.archive;

import com.cleanroommc.cleanroom.util.AtomicFiles;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanMap;

import com.google.common.base.Preconditions;
import com.google.common.base.Splitter;
import com.google.common.io.ByteStreams;
import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import com.google.common.math.LongMath;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.ArchiveOutputStream;
import org.apache.commons.compress.archivers.ArchiveStreamFactory;
import org.apache.commons.compress.archivers.cpio.CpioArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.compressors.CompressorException;
import org.apache.commons.compress.compressors.CompressorStreamFactory;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipParameters;
import org.apache.commons.compress.compressors.lz4.BlockLZ4CompressorOutputStream;
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorOutputStream;
import org.apache.commons.compress.compressors.lz77support.Parameters;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorOutputStream;
import org.apache.commons.io.function.IOBiConsumer;
import org.apache.commons.io.function.IOConsumer;
import org.apache.commons.io.function.IOFunction;
import org.jspecify.annotations.Nullable;
import org.tukaani.xz.LZMA2Options;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Creates, extracts, edits archives and compresses files.
 * <pre>{@code
 * Archives.extract(archive).strip(1).to(dir);
 *
 * Archives.pack(dir, readme).to(archive, Archives.Format.TAR);
 *
 * Archives.compress(dir).to(archive, Archives.Format.TAR, Archives.Compression.LZMA2_9);
 *
 * Archives.compress(file).to(compressed);
 *
 * Archives.edit(jar, root -> Files.delete(root.resolve("META-INF/MANIFEST.MF")));
 * }</pre>
 * Packing and compressing take any mix of files and directories. Files go in under their name and directories add
 * their content.
 * <p>
 * Extraction reads every {@link Format}, detecting it from the content, so file extensions do not matter.
 * It stops past 4 GiB, before the target's disk runs low, or when the entries grow unreasonably many, so a
 * decompression bomb fails instead of filling the disk. A failed extraction leaves the target as it was.
 * Entries that would land outside the target, or reach outside it through an existing link, fail the extraction.
 * <p>
 * Extracted files keep the executable bit where the archive records one.
 * <p>
 * Links and special files are never created, extraction skips them and packing leaves symbolic links out.
 * <p>
 * Zips and jars can be changed in place through a {@link FileSystem}, see {@link #edit} and {@link #open}.
 * Extraction may target a path inside such a file system, which turns any supported archive into a zip.
 * <p>
 * Created archives and compressed files are written to a temporary file first, so the target is never left half written.
 */
public final class Archives {

    private static final long RESERVE = 1L << 30;
    private static final long DEFAULT_LIMIT = 4L << 30;
    private static final int MEMORY_LIMIT_KIB = 256 * 1024;
    private static final int MAX_ENTRIES = 100000;
    /**
     * Set by 7-Zip when the high 16 bits of the Windows attributes hold a Unix mode.
     */
    private static final int UNIX_EXTENSION = 0x8000;
    private static final int TYPE_MASK = 0170000;
    private static final int TYPE_FILE = 0100000;
    private static final int TYPE_DIRECTORY = 0040000;

    private Archives() { }

    public static Extraction extract(Path archive) {
        return new Extraction(archive);
    }

    public static Packing pack(Path... sources) {
        return new Packing(List.of(sources));
    }

    /**
     * Opens an existing zip or jar as a file system.
     * Changes are written back on close, including those made before a failure
     * <p>
     * {@link #edit} applies all or nothing.
     */
    public static FileSystem open(Path zip) throws IOException {
        return fileSystem(zip, false);
    }

    /**
     * Edits a zip or jar in-place, creating it when missing.
     * The editor gets the archive's root and its changes land together once it returns,
     * or not at all if it throws.
     */
    public static void edit(Path zip, IOConsumer<Path> editor) throws IOException {
        AtomicFiles.write(zip, temp -> {
            if (Files.exists(zip)) {
                Files.copy(zip, temp, StandardCopyOption.COPY_ATTRIBUTES);
            }
            try (FileSystem fs = fileSystem(temp, true)) {
                editor.accept(fs.getPath("/"));
            }
        });
    }

    public static Compressing compress(Path... sources) {
        return new Compressing(List.of(sources));
    }

    /**
     * Decompresses a single file, detecting its compression from the content.
     * It is bounded by the target's free disk space like extraction.
     */
    public static void decompress(Path file, Path target) throws IOException {
        try (InputStream raw = new BufferedInputStream(
                Files.newInputStream(file)); InputStream in = compressors().createCompressorInputStream(raw)) {
            writeStream(target, out -> new Budget(target.toAbsolutePath().getParent(), false, DEFAULT_LIMIT).copy(in,
                            out));
        }
    }

    private static FileSystem fileSystem(Path zip, boolean create) throws IOException {
        return FileSystems.newFileSystem(zip, Map.of("create", create, "enablePosixFileAttributes", true));
    }

    private static CompressorStreamFactory compressors() {
        return new CompressorStreamFactory(true, MEMORY_LIMIT_KIB);
    }

    /**
     * Opens an archive as a stream, decompressing it first if need be.
     */
    private static ArchiveInputStream<?> stream(Path file) throws IOException {
        InputStream in = new BufferedInputStream(Files.newInputStream(file));
        try {
            String compression;
            try {
                compression = CompressorStreamFactory.detect(in);
            } catch (CompressorException _) {
                compression = null;
            }
            if (compression != null) {
                in = new BufferedInputStream(compressors().createCompressorInputStream(compression, in));
            }
            return new ArchiveStreamFactory().createArchiveInputStream(in);
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
    }

    private static int mode(ArchiveEntry entry) {
        return switch (entry) {
            case TarArchiveEntry tar -> tar.getMode();
            case ZipArchiveEntry zip -> zip.getUnixMode();
            case CpioArchiveEntry cpio -> (int) cpio.getMode();
            case SevenZArchiveEntry sevenZ when sevenZ.getHasWindowsAttributes()
                    && (sevenZ.getWindowsAttributes() & UNIX_EXTENSION) != 0 -> sevenZ.getWindowsAttributes() >>> 16;
            default -> 0;
        };
    }

    /**
     * Packs the sources, storing the entries uncompressed when {@code compression} is null.
     * Zips are written to the file directly, as stored entries need their sizes patched in after the data.
     */
    private static void archive(List<Path> sources, Path archive, Format format, @Nullable Compression compression)
            throws IOException {
        switch (format) {
            case ZIP -> {
                Preconditions.checkArgument(compression == null || compression.algorithm == Algorithm.DEFLATE,
                        "Zips cannot hold %s", compression);
                packStream(sources, archive, temp -> {
                    ZipArchiveOutputStream zip = new ZipArchiveOutputStream(temp);
                    if (compression == null) {
                        zip.setMethod(ZipArchiveOutputStream.STORED);
                    } else {
                        zip.setLevel(compression.level);
                    }
                    return zip;
                });
            }
            case TAR ->
                    packStream(sources, archive, temp -> {
                        OutputStream out = new BufferedOutputStream(Files.newOutputStream(temp));
                        TarArchiveOutputStream tar = new TarArchiveOutputStream(compression == null
                                        ? out
                                        : compression.wrap(out));
                        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                        tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
                        return tar;
                    });
            case SEVEN_Z ->
                    sevenZ(sources, archive,
                            compression == null
                                    ? new SevenZMethodConfiguration(SevenZMethod.COPY)
                                    : compression.sevenZ());
            default -> { }
        }
    }

    /**
     * Packs the sources through an archive stream.
     * <p>
     * Only POSIX permissions mark a file as executable, because Windows reports nearly every file as executable.
     */
    private static <E extends ArchiveEntry> void packStream(List<Path> sources, Path archive,
            IOFunction<Path, ArchiveOutputStream<E>> opener) throws IOException {
        AtomicFiles.write(archive, temp -> {
            try (ArchiveOutputStream<E> out = opener.apply(temp)) {
                walk(sources, archive, (path, name) -> {
                    E entry = out.createArchiveEntry(path, name, LinkOption.NOFOLLOW_LINKS);
                    boolean file = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
                    PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class);
                    if (file
                            && view != null
                            && view.readAttributes().permissions().contains(PosixFilePermission.OWNER_EXECUTE)) {
                        switch (entry) {
                            case TarArchiveEntry tar -> tar.setMode(tar.getMode() | 0111);
                            case ZipArchiveEntry zip -> zip.setUnixMode(0100755);
                            default -> { }
                        }
                    }
                    out.putArchiveEntry(entry);
                    if (file) {
                        Files.copy(path, out);
                    }
                    out.closeArchiveEntry();
                });
            }
        });
    }

    private static void sevenZ(List<Path> sources, Path archive, SevenZMethodConfiguration method) throws IOException {
        AtomicFiles.write(archive, temp -> {
            try (SevenZOutputFile out = new SevenZOutputFile(Files.newByteChannel(temp, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE))) {
                out.setContentMethods(List.of(method));
                walk(sources, archive, (path, name) -> {
                    SevenZArchiveEntry entry = out.createArchiveEntry(path, name, LinkOption.NOFOLLOW_LINKS);
                    boolean file = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
                    PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class);
                    if (file
                            && view != null
                            && view.readAttributes().permissions().contains(PosixFilePermission.OWNER_EXECUTE)) {
                        entry.setHasWindowsAttributes(true);
                        entry.setWindowsAttributes(UNIX_EXTENSION | 0100755 << 16);
                    }
                    out.putArchiveEntry(entry);
                    if (file) {
                        out.write(path);
                    }
                    out.closeArchiveEntry();
                });
            }
        });
    }

    /**
     * Visits every file and directory to pack with its entry name, leaving out symbolic links.
     * <p>
     * Sources and the archive's parent are resolved first as a walk never descends into a symbolically linked root.
     * <p>
     * Refuses an archive whose path leads back into a source through a symbolic link.
     */
    private static void walk(List<Path> sources, Path archive, IOBiConsumer<Path, String> visitor) throws IOException {
        Preconditions.checkArgument(!sources.isEmpty(), "Nothing to archive into %s", archive);
        Path parent = archive.toAbsolutePath().getParent().toRealPath();
        Obj2BooleanMap<String> directoryByName = Obj2BooleanMap.create();
        for (Path source : sources) {
            Path root = source.toRealPath();
            Preconditions.checkArgument(!parent.startsWith(root), "Archive %s lies inside its source %s", archive,
                    source);
            try (Stream<Path> paths = Files.walk(root)) {
                for (Path path : (Iterable<Path>) paths::iterator) {
                    if (Files.isSymbolicLink(path) || path.equals(root) && Files.isDirectory(path)) {
                        continue;
                    }
                    String name = path.equals(root)
                            ? root.getFileName().toString()
                            : root.relativize(path).toString().replace(File.separatorChar, '/');
                    boolean directory = Files.isDirectory(path);
                    if (directoryByName.containsKey(name)) {
                        Preconditions.checkArgument(directoryByName.get(name) && directory, "Sources share the name %s",
                                name);
                        continue;
                    }
                    directoryByName.put(name, directory);
                    visitor.accept(path, name);
                }
            }
        }
    }

    private static void writeStream(Path target, IOConsumer<OutputStream> writer) throws IOException {
        AtomicFiles.write(target, temp -> {
            try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(temp))) {
                writer.accept(out);
            }
        });
    }

    /**
     * The archive formats packing and compressing write, and extraction reads. Jars are zips.
     */
    public enum Format {

        ZIP(Compression.DEFLATE_6),
        TAR(Compression.ZSTD_3),
        SEVEN_Z(Compression.LZMA2_6);

        /**
         * The best algorithm the format holds, at its default level.
         */
        private final Compression compression;

        Format(Compression compression) {
            this.compression = compression;
        }

    }

    public enum Compression {

        ZSTD_1(Algorithm.ZSTD, 1),
        ZSTD_2(Algorithm.ZSTD, 2),
        ZSTD_3(Algorithm.ZSTD, 3),
        ZSTD_4(Algorithm.ZSTD, 4),
        ZSTD_5(Algorithm.ZSTD, 5),
        ZSTD_6(Algorithm.ZSTD, 6),
        ZSTD_7(Algorithm.ZSTD, 7),
        ZSTD_8(Algorithm.ZSTD, 8),
        ZSTD_9(Algorithm.ZSTD, 9),
        ZSTD_10(Algorithm.ZSTD, 10),
        ZSTD_11(Algorithm.ZSTD, 11),
        ZSTD_12(Algorithm.ZSTD, 12),
        ZSTD_13(Algorithm.ZSTD, 13),
        ZSTD_14(Algorithm.ZSTD, 14),
        ZSTD_15(Algorithm.ZSTD, 15),
        ZSTD_16(Algorithm.ZSTD, 16),
        ZSTD_17(Algorithm.ZSTD, 17),
        ZSTD_18(Algorithm.ZSTD, 18),
        ZSTD_19(Algorithm.ZSTD, 19),

        DEFLATE_1(Algorithm.DEFLATE, 1),
        DEFLATE_2(Algorithm.DEFLATE, 2),
        DEFLATE_3(Algorithm.DEFLATE, 3),
        DEFLATE_4(Algorithm.DEFLATE, 4),
        DEFLATE_5(Algorithm.DEFLATE, 5),
        DEFLATE_6(Algorithm.DEFLATE, 6),
        DEFLATE_7(Algorithm.DEFLATE, 7),
        DEFLATE_8(Algorithm.DEFLATE, 8),
        DEFLATE_9(Algorithm.DEFLATE, 9),

        LZMA2_0(Algorithm.LZMA2, 0),
        LZMA2_1(Algorithm.LZMA2, 1),
        LZMA2_2(Algorithm.LZMA2, 2),
        LZMA2_3(Algorithm.LZMA2, 3),
        LZMA2_4(Algorithm.LZMA2, 4),
        LZMA2_5(Algorithm.LZMA2, 5),
        LZMA2_6(Algorithm.LZMA2, 6),
        LZMA2_7(Algorithm.LZMA2, 7),
        LZMA2_8(Algorithm.LZMA2, 8),
        LZMA2_9(Algorithm.LZMA2, 9),

        BZIP2_1(Algorithm.BZIP2, 1),
        BZIP2_2(Algorithm.BZIP2, 2),
        BZIP2_3(Algorithm.BZIP2, 3),
        BZIP2_4(Algorithm.BZIP2, 4),
        BZIP2_5(Algorithm.BZIP2, 5),
        BZIP2_6(Algorithm.BZIP2, 6),
        BZIP2_7(Algorithm.BZIP2, 7),
        BZIP2_8(Algorithm.BZIP2, 8),
        BZIP2_9(Algorithm.BZIP2, 9),

        LZ4_FAST(Algorithm.LZ4, 0),
        LZ4(Algorithm.LZ4, 0),
        LZ4_SMALL(Algorithm.LZ4, 0);

        private final Algorithm algorithm;
        private final int level;

        Compression(Algorithm algorithm, int level) {
            this.algorithm = algorithm;
            this.level = level;
        }

        OutputStream wrap(OutputStream out) throws IOException {
            return switch (algorithm) {
                case ZSTD ->
                        ZstdCompressorOutputStream.builder()
                                .setOutputStream(out)
                                .setLevel(level)
                                .setChecksum(true)
                                .get();
                case DEFLATE -> {
                    GzipParameters parameters = new GzipParameters();
                    parameters.setCompressionLevel(level);
                    yield new GzipCompressorOutputStream(out, parameters);
                }
                case LZMA2 ->
                        XZCompressorOutputStream.builder()
                                .setOutputStream(out)
                                .setLzma2Options(new LZMA2Options(level))
                                .get();
                case BZIP2 -> new BZip2CompressorOutputStream(out, level);
                case LZ4 -> {
                    Parameters.Builder lz77 = BlockLZ4CompressorOutputStream.createParameterBuilder();
                    lz77 = switch (this) {
                        case LZ4_FAST -> lz77.tunedForSpeed();
                        case LZ4_SMALL -> lz77.tunedForCompressionRatio();
                        default -> lz77;
                    };
                    yield new FramedLZ4CompressorOutputStream(out, new FramedLZ4CompressorOutputStream.Parameters(
                                    FramedLZ4CompressorOutputStream.BlockSize.M4, lz77.build()));
                }
            };
        }

        SevenZMethodConfiguration sevenZ() throws IOException {
            return switch (algorithm) {
                case DEFLATE -> new SevenZMethodConfiguration(SevenZMethod.DEFLATE, level);
                case LZMA2 -> new SevenZMethodConfiguration(SevenZMethod.LZMA2, new LZMA2Options(level));
                case BZIP2 -> new SevenZMethodConfiguration(SevenZMethod.BZIP2, level);
                case ZSTD, LZ4 -> throw new IllegalArgumentException("7z cannot hold " + this);
            };
        }

    }

    private enum Algorithm {

        ZSTD,
        DEFLATE,
        LZMA2,
        BZIP2,
        LZ4

    }

    public static final class Extraction {

        private final Path archive;

        private Function<String, @Nullable String> mapper = name -> name;
        private boolean trusted;
        private long limit = DEFAULT_LIMIT;

        private Extraction(Path archive) {
            this.archive = archive;
        }

        /**
         * Maps entry names, as earlier steps left them, to the relative paths they are extracted to.
         * Entries mapped to null are skipped.
         */
        public Extraction map(Function<String, @Nullable String> mapper) {
            Function<String, @Nullable String> previous = this.mapper;
            this.mapper = name -> {
                String mapped = previous.apply(name);
                return mapped == null ? null : mapper.apply(mapped);
            };
            return this;
        }

        /**
         * Skips entries whose name, as earlier steps left it, fails the filter.
         */
        public Extraction filter(Predicate<String> filter) {
            return map(name -> filter.test(name) ? name : null);
        }

        /**
         * Drops the leading {@code count} directories from entry names,
         * like {@code tar --strip-components}.
         * <p>
         * Entries with no more than {@code count} directories are skipped.
         */
        public Extraction strip(int count) {
            Preconditions.checkArgument(count >= 0, "Cannot strip %s components", count);
            return map(name -> {
                List<String> parts = Splitter.on('/')
                        .omitEmptyStrings()
                        .splitToStream(name)
                        .filter(part -> !part.equals("."))
                        .toList();
                return parts.size() > count ? String.join("/", parts.subList(count, parts.size())) : null;
            });
        }

        /**
         * Sets how many bytes extraction may write, 4 GiB by default.
         * The target's free disk space still bounds it.
         */
        public Extraction limit(long bytes) {
            Preconditions.checkArgument(bytes >= 0, "Cannot limit extraction to %s bytes", bytes);
            this.limit = bytes;
            return this;
        }

        /**
         * Lifts the bounds against decompression bombs, for archives whose exact content is vetted, such as by a pinned hash.
         */
        public Extraction trusted() {
            this.trusted = true;
            return this;
        }

        /**
         * Extracts under {@code target}, replacing files that already exist.
         *
         * @throws IOException if the archive breaks a bound or cannot be read, the target is then left as it was
         */
        public void to(Path target) throws IOException {
            Path root = target.toAbsolutePath().normalize();
            Path outermost = null;
            for (Path path = root; path != null && Files.notExists(path); path = path.getParent()) {
                outermost = path;
            }
            Files.createDirectories(root);
            Staging staging = new Staging(root, mapper, new Budget(root, trusted, limit));
            if (outermost != null) {
                staging.created.add(outermost);
            }
            try {
                unpackAll(staging);
                staging.commit();
            } catch (Throwable t) {
                staging.rollback(t);
                throw t;
            }
        }

        /**
         * Unpacks every entry into {@code staging}.
         * <p>
         * Zips are read through their central directory, which a streaming reader cannot see.
         * <p>
         * 7z archives are read in order, as random access decodes a solid block again for every entry.
         */
        private void unpackAll(Staging staging) throws IOException {
            byte[] signature;
            try (InputStream in = Files.newInputStream(archive)) {
                signature = in.readNBytes(6);
            }
            if (ZipArchiveInputStream.matches(signature, signature.length)) {
                try (ZipFile zip = ZipFile.builder().setPath(archive).get()) {
                    // One at a time, so the budget stops an oversized directory before it is copied
                    for (var entries = zip.getEntries(); entries.hasMoreElements();) {
                        ZipArchiveEntry entry = entries.nextElement();
                        try (InputStream in = zip.getInputStream(entry)) {
                            staging.unpack(entry, in);
                        }
                    }
                }
            } else if (SevenZFile.matches(signature, signature.length)) {
                try (SevenZFile sevenZ = SevenZFile.builder()
                        .setPath(archive)
                        .setMaxMemoryLimitKiB(MEMORY_LIMIT_KIB)
                        .get()) {
                    InputStream in = new InputStream() {

                        @Override
                        public int read() throws IOException {
                            return sevenZ.read();
                        }

                        @Override
                        public int read(byte[] b, int off, int len) throws IOException {
                            return sevenZ.read(b, off, len);
                        }

                    };
                    for (SevenZArchiveEntry entry; (entry = sevenZ.getNextEntry()) != null;) {
                        staging.unpack(entry, in);
                    }
                }
            } else {
                try (ArchiveInputStream<?> in = stream(archive)) {
                    for (ArchiveEntry entry; (entry = in.getNextEntry()) != null;) {
                        staging.unpack(entry, in);
                    }
                }
            }
        }

    }

    public static final class Packing {

        private final List<Path> sources;

        private Packing(List<Path> sources) {
            this.sources = sources;
        }

        /**
         * Packs the sources into {@code archive} uncompressed, keeping the executable bit.
         */
        public void to(Path archive, Format format) throws IOException {
            archive(sources, archive, format, null);
        }

    }

    public static final class Compressing {

        private final List<Path> sources;

        private Compressing(List<Path> sources) {
            this.sources = sources;
        }

        /**
         * Compresses a single file as is with zstd at its default level, without an archive around it.
         */
        public void to(Path target) throws IOException {
            to(target, Compression.ZSTD_3);
        }

        /**
         * Compresses a single file as is, without an archive around it.
         */
        public void to(Path target, Compression compression) throws IOException {
            Preconditions.checkArgument(sources.size() == 1 && Files.isRegularFile(sources.getFirst()),
                    "Only a single file compresses without an archive, not %s", sources);
            writeStream(target, out -> {
                try (OutputStream compressed = compression.wrap(out)) {
                    Files.copy(sources.getFirst(), compressed);
                }
            });
        }

        /**
         * Packs the sources into an {@code archive} compressed
         * with the best algorithm the format holds at its default level.
         * <p>
         * {@code zstd} for tars, LZMA2 for 7z and DEFLATE for zips.
         */
        public void to(Path archive, Format format) throws IOException {
            to(archive, format, format.compression);
        }

        /**
         * Packs the sources into a compressed {@code archive}, keeping the executable bit.
         */
        public void to(Path archive, Format format, Compression compression) throws IOException {
            archive(sources, archive, format, compression);
        }

    }

    private static final class Budget {

        private final long maxBytes;
        private final int maxEntries;

        private long bytes;
        private int entries;

        Budget(Path target, boolean trusted, long limit) throws IOException {
            if (trusted) {
                this.maxBytes = Long.MAX_VALUE;
                this.maxEntries = Integer.MAX_VALUE;
            } else {
                long usable = Files.getFileStore(target).getUsableSpace();
                this.maxBytes = Math.min(limit, usable - Math.min(RESERVE, usable / 2));
                this.maxEntries = MAX_ENTRIES;
            }
        }

        void entry() throws IOException {
            if (++entries > maxEntries) {
                throw new IOException("Archive holds more than " + maxEntries + " entries");
            }
        }

        /**
         * Copies within the budget. It reads one byte past it, so reaching it exactly is not mistaken for exceeding it.
         */
        void copy(InputStream in, OutputStream out) throws IOException {
            bytes += ByteStreams.limit(in, LongMath.saturatedAdd(maxBytes - bytes, 1)).transferTo(out);
            if (bytes > maxBytes) {
                throw new IOException("Archive expands past the " + maxBytes
                                + " bytes it may write, refusing a possible decompression bomb");
            }
        }

    }

    private static final class Staging {

        private final Path root;
        private final Path realRoot;
        private final Function<String, @Nullable String> mapper;
        private final Budget budget;
        private final String suffix = "." + UUID.randomUUID() + ".part";
        /**
         * Destinations mapped to the temporary files holding their content.
         */
        private final Map<Path, Path> staged = new HashMap<>();
        /**
         * The outermost directories this extraction created.
         */
        private final List<Path> created = new ArrayList<>();
        /**
         * Files moved aside by {@link #commit}, mapped to where they were.
         */
        private final Map<Path, Path> replaced = new HashMap<>();
        private final List<Path> placed = new ArrayList<>();

        Staging(Path root, Function<String, @Nullable String> mapper, Budget budget) throws IOException {
            this.root = root;
            this.realRoot = root.toRealPath();
            this.mapper = mapper;
            this.budget = budget;
        }

        /**
         * Writes one entry beside its destination, skipping links and special files.
         * Tar entries are checked by type, as {@code isFile()} holds for every tar entry but directories.
         */
        void unpack(ArchiveEntry entry, InputStream in) throws IOException {
            budget.entry();
            int type = mode(entry) & TYPE_MASK;
            boolean special = type != 0 && type != TYPE_FILE && type != TYPE_DIRECTORY
                    || switch (entry) {
                        case TarArchiveEntry tar ->
                                tar.isSymbolicLink()
                                        || tar.isLink()
                                        || tar.isCharacterDevice()
                                        || tar.isBlockDevice()
                                        || tar.isFIFO();
                        case SevenZArchiveEntry sevenZ -> sevenZ.isAntiItem();
                        default -> false;
                    };
            if (special) {
                CleanroomLog.main().warn("Skipping link or special file {} in archive", entry.getName());
                return;
            }
            String name = mapper.apply(entry.getName());
            if (name == null) {
                return;
            }
            Path path;
            try {
                path = root.resolve(name).normalize();
            } catch (InvalidPathException e) {
                throw new IOException("Archive entry has an invalid name: " + entry.getName(), e);
            }
            if (!path.startsWith(root)) {
                throw new IOException("Archive entry escapes the target directory: " + entry.getName());
            }
            if (path.equals(root)) {
                return;
            }
            if (entry.isDirectory()) {
                directories(path, entry);
                return;
            }
            directories(path.getParent(), entry);
            Path temp = path.resolveSibling(path.getFileName() + suffix);
            Path previous = staged.put(path, temp);
            if (previous != null) {
                Files.delete(previous);
            }
            try (OutputStream out = Files.newOutputStream(temp, StandardOpenOption.CREATE_NEW)) {
                budget.copy(in, out);
            }
            PosixFileAttributeView view = Files.getFileAttributeView(temp, PosixFileAttributeView.class);
            if ((mode(entry) & 0100) != 0 && view != null) {
                Set<PosixFilePermission> permissions = new HashSet<>(view.readAttributes().permissions());
                permissions.add(PosixFilePermission.OWNER_EXECUTE);
                view.setPermissions(permissions);
            }
        }

        /**
         * Moves every written file into place. A link in the way is replaced, not written through.
         */
        void commit() throws IOException {
            for (Map.Entry<Path, Path> file : staged.entrySet()) {
                Path path = file.getKey();
                if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    Path aside = path.resolveSibling(path.getFileName() + suffix + ".old");
                    Files.move(path, aside);
                    replaced.put(aside, path);
                }
                Files.move(file.getValue(), path, StandardCopyOption.REPLACE_EXISTING);
                placed.add(path);
            }
            staged.clear();
            placed.clear();
            created.clear();
            for (Path aside : replaced.keySet()) {
                try {
                    Files.delete(aside);
                } catch (IOException e) {
                    CleanroomLog.main().warn("Could not delete the replaced file {}", aside, e);
                }
            }
            replaced.clear();
        }

        void rollback(Throwable failure) {
            try {
                for (Path path : placed) {
                    Files.deleteIfExists(path);
                }
                for (Map.Entry<Path, Path> file : replaced.entrySet()) {
                    Files.move(file.getKey(), file.getValue(), StandardCopyOption.REPLACE_EXISTING);
                }
                for (Path temp : staged.values()) {
                    Files.deleteIfExists(temp);
                }
                for (Path directory : created.reversed()) {
                    MoreFiles.deleteRecursively(directory, RecursiveDeleteOption.ALLOW_INSECURE);
                }
            } catch (IOException | RuntimeException e) {
                failure.addSuppressed(e);
            }
        }

        private void directories(Path directory, ArchiveEntry entry) throws IOException {
            Path outermost = null;
            Path existing = directory;
            while (!existing.equals(root) && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
                outermost = existing;
                existing = existing.getParent();
            }
            // Checked before creating, or a link would have directories made outside the target
            if (!existing.toRealPath().startsWith(realRoot)) {
                throw new IOException("Archive entry reaches outside the target directory through a link: "
                                + entry.getName());
            }
            Files.createDirectories(directory);
            if (outermost != null) {
                created.add(outermost);
            }
        }

    }

}
