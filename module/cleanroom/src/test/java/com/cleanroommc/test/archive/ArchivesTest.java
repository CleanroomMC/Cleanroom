/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.archive;

import com.cleanroommc.cleanroom.archive.Archives;
import com.cleanroommc.cleanroom.archive.Archives.Compression;
import com.cleanroommc.cleanroom.archive.Archives.Format;
import com.cleanroommc.test.TestZips;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIOException;
import static org.junit.jupiter.params.provider.Arguments.arguments;

public class ArchivesTest {

    @TempDir Path root;

    private Path source;
    private Path target;

    static Stream<Arguments> archives() {
        return Stream.of(arguments(Format.ZIP, null), arguments(Format.TAR, null), arguments(Format.SEVEN_Z, null),
                arguments(Format.ZIP, Compression.DEFLATE_9), arguments(Format.TAR, Compression.ZSTD_19), arguments(
                        Format.TAR, Compression.DEFLATE_9),
                arguments(Format.TAR, Compression.LZMA2_6), arguments(Format.TAR, Compression.BZIP2_9), arguments(
                        Format.TAR, Compression.LZ4_SMALL),
                arguments(Format.SEVEN_Z, Compression.DEFLATE_9), arguments(Format.SEVEN_Z, Compression.LZMA2_6),
                arguments(Format.SEVEN_Z, Compression.BZIP2_9));
    }

    @BeforeEach
    void setUp() throws IOException {
        source = root.resolve("source");
        target = root.resolve("target");
        Path script = Files.createDirectories(source.resolve("repo/bin")).resolve("run.sh");
        Files.writeString(script, "#!/bin/sh");
        script.toFile().setExecutable(true);
        Files.writeString(source.resolve("repo/readme.txt"), "hello");
        Files.createFile(source.resolve("repo/empty.txt"));
        Files.createDirectories(source.resolve("repo/empty"));
    }

    @ParameterizedTest
    @MethodSource("archives")
    void archivesPackAndExtract(Format format, @Nullable Compression compression) throws IOException {
        Path archive = root.resolve("archive");
        if (compression == null) {
            Archives.pack(source).to(archive, format);
        } else {
            Archives.compress(source).to(archive, format, compression);
        }
        Archives.extract(archive).to(target);
        assertThat(target.resolve("repo/readme.txt")).hasContent("hello");
        assertThat(target.resolve("repo/empty.txt")).isEmptyFile();
        assertThat(target.resolve("repo/empty")).isDirectory();
        assertThat(target.resolve("repo/bin/run.sh")).hasContent("#!/bin/sh").isExecutable();
    }

    @Test
    void zipsAreEditedAllOrNothing() throws IOException {
        Path zip = root.resolve("a.zip");
        Archives.pack(source).to(zip, Format.ZIP);
        Archives.edit(zip, zipRoot -> {
            Files.writeString(zipRoot.resolve("repo/added.txt"), "added");
            Files.delete(zipRoot.resolve("repo/readme.txt"));
        });
        assertThatIOException().isThrownBy(() -> Archives.edit(zip, zipRoot -> {
            Files.delete(zipRoot.resolve("repo/added.txt"));
            throw new IOException("abort");
        }));
        Archives.extract(zip).to(target);
        assertThat(target.resolve("repo/added.txt")).hasContent("added");
        assertThat(target.resolve("repo/readme.txt")).doesNotExist();
        assertThat(target.resolve("repo/bin/run.sh")).isExecutable();
    }

    @Test
    void linksAreNotWrittenThrough() throws IOException {
        Path tar = root.resolve("evil.tar");
        try (TarArchiveOutputStream out = new TarArchiveOutputStream(Files.newOutputStream(tar))) {
            TarArchiveEntry link = new TarArchiveEntry("link", TarConstants.LF_SYMLINK);
            link.setLinkName(root.toString());
            out.putArchiveEntry(link);
            out.closeArchiveEntry();
            TarArchiveEntry file = new TarArchiveEntry("link/evil.txt");
            file.setSize(1);
            out.putArchiveEntry(file);
            out.write(1);
            out.closeArchiveEntry();
        }
        Archives.extract(tar).to(target);
        assertThat(Files.isSymbolicLink(target.resolve("link"))).isFalse();
        assertThat(target.resolve("link/evil.txt")).exists();
        assertThat(root.resolve("evil.txt")).doesNotExist();
    }

    /**
     * Skipped entries still count, so a bomb of empty entries fails before anything is written.
     */
    @Test
    void entryCountIsBoundedUnlessTrusted() throws IOException {
        Path zip = root.resolve("many.zip");
        try (ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(zip)))) {
            for (int i = 0; i <= 100_000; i++) {
                out.putNextEntry(new ZipEntry(Integer.toString(i)));
            }
        }
        assertThatIOException()
                .isThrownBy(() -> Archives.extract(zip).filter(name -> false).to(target))
                .withMessageContaining("entries");
        Archives.extract(zip).filter(name -> false).trusted().to(target);
    }

    @Test
    void failedExtractionLeavesTargetAsItWas() throws IOException {
        Files.writeString(Files.createDirectories(target.resolve("repo")).resolve("readme.txt"), "old");
        Path zip = zip("repo/readme.txt", "new", "repo/added/a.txt", "a", "../evil.txt", "evil");
        assertThatIOException().isThrownBy(() -> Archives.extract(zip).to(target)).withMessageContaining("escapes");
        assertThat(target.resolve("repo/readme.txt")).hasContent("old");
        try (Stream<Path> files = Files.walk(target)) {
            assertThat(files).containsExactlyInAnyOrder(target, target.resolve("repo"),
                    target.resolve("repo/readme.txt"));
        }
    }

    @Test
    void linksInTargetAreNotFollowed() throws IOException {
        Path outside = Files.createDirectories(root.resolve("outside"));
        Files.createSymbolicLink(Files.createDirectories(target).resolve("link"), outside);
        Path zip = zip("link/evil.txt", "evil");
        assertThatIOException()
                .isThrownBy(() -> Archives.extract(zip).to(target))
                .withMessageContaining("through a link");
        assertThat(outside).isEmptyDirectory();
    }

    @Test
    void extractionIsLimited() throws IOException {
        Path zip = zip("big.txt", "x".repeat(1 << 20));
        assertThatIOException()
                .isThrownBy(() -> Archives.extract(zip).limit(1024).to(target))
                .withMessageContaining("expands past");
        assertThat(target.resolve("big.txt")).doesNotExist();
        Archives.extract(zip).limit(1 << 20).to(target);
        assertThat(target.resolve("big.txt")).hasSize(1 << 20);
    }

    /**
     * Writes a zip of alternating entry names and contents.
     */
    private Path zip(String... entries) throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 0; i < entries.length; i += 2) {
            files.put(entries[i], entries[i + 1].getBytes(UTF_8));
        }
        return Files.write(root.resolve("test.zip"), TestZips.zip(files));
    }

}
