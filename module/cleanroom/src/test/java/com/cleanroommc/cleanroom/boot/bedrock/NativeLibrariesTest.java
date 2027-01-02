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

import com.cleanroommc.cleanroom.cache.Cache;
import com.cleanroommc.platformutils.Architecture;
import com.cleanroommc.platformutils.LibC;
import com.cleanroommc.platformutils.OperatingSystem;
import com.cleanroommc.platformutils.Platform;
import com.cleanroommc.test.TestZips;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.cleanroommc.platformutils.Architecture.ARM32;
import static com.cleanroommc.platformutils.Architecture.ARM64;
import static com.cleanroommc.platformutils.Architecture.PPC64LE;
import static com.cleanroommc.platformutils.Architecture.RISCV64;
import static com.cleanroommc.platformutils.Architecture.X64;
import static com.cleanroommc.platformutils.Architecture.X86;
import static com.cleanroommc.platformutils.OperatingSystem.FREE_BSD;
import static com.cleanroommc.platformutils.OperatingSystem.LINUX;
import static com.cleanroommc.platformutils.OperatingSystem.MAC_OS;
import static com.cleanroommc.platformutils.OperatingSystem.WINDOWS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NativeLibrariesTest {

    private final List<String> preloaded = new ArrayList<>();

    @TempDir Path dir;

    /**
     * A 64-bit binary links {@code needed} through one load segment, a dynamic table and its strings.
     */
    private static byte[] elf(boolean wide, int machine, int abi, String... needed) {
        byte[] strings = ("\0" + String.join("\0", needed) + "\0").getBytes(StandardCharsets.UTF_8);
        int dynamic = 176;
        int entries = needed.length + 2;
        int stringsAt = dynamic + entries * 16;
        ByteBuffer buffer = ByteBuffer.allocate(needed.length == 0 ? 64 : stringsAt + strings.length)
                .order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(new byte[] { 0x7F, 'E', 'L', 'F', (byte) (wide ? 2 : 1), 1, 1, (byte) abi });
        buffer.putShort(18, (short) machine);
        if (needed.length > 0) {
            buffer.putLong(32, 64).putShort(54, (short) 56).putShort(56, (short) 2);
            buffer.putInt(64, 1).putLong(72, 0).putLong(80, 0).putLong(96, buffer.capacity());
            buffer.putInt(120, 2).putLong(128, dynamic).putLong(136, dynamic).putLong(152, entries * 16L);
            buffer.putLong(dynamic, 5).putLong(dynamic + 8, stringsAt);
            int at = dynamic + 16;
            int offset = 1;
            for (String name : needed) {
                buffer.putLong(at, 1).putLong(at + 8, offset);
                at += 16;
                offset += name.length() + 1;
            }
            buffer.put(stringsAt, strings);
        }
        return buffer.array();
    }

    private static byte[] elf(int machine, String... needed) {
        return elf(true, machine, 0, needed);
    }

    /**
     * One section maps RVA 0x1000 to file offset 0x200, holding the import descriptors and their names.
     */
    private static byte[] pe(int machine, String... imports) {
        ByteBuffer buffer = ByteBuffer.allocate(0x400).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putShort(0, (short) 0x5A4D).putInt(0x3C, 0x40).putInt(0x40, 0x00004550).putShort(0x44, (short) machine);
        buffer.putShort(0x46, (short) 1).putShort(0x54, (short) 240);
        int optional = 0x58;
        buffer.putShort(optional, (short) 0x20B).putInt(optional + 108, 16);
        buffer.putInt(optional + 112 + 8, imports.length == 0 ? 0 : 0x1000);
        int section = optional + 240;
        buffer.putInt(section + 8, 0x200)
                .putInt(section + 12, 0x1000)
                .putInt(section + 16, 0x200)
                .putInt(section + 20, 0x200);
        int names = 0x300;
        for (int i = 0; i < imports.length; i++) {
            buffer.putInt(0x200 + i * 20 + 12, 0x1000 + names - 0x200);
            buffer.put(names, imports[i].getBytes(StandardCharsets.UTF_8));
            names += imports[i].length() + 1;
        }
        return buffer.array();
    }

    private static byte[] machO(int cpu, String... dylibs) {
        ByteBuffer buffer = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buffer.putInt(0, 0xFEEDFACF).putInt(4, cpu).putInt(16, dylibs.length);
        int at = 32;
        for (String name : dylibs) {
            int size = 24 + (name.length() + 8 & ~7);
            buffer.putInt(at, 0xC).putInt(at + 4, size).putInt(at + 8, 24);
            buffer.put(at + 24, name.getBytes(StandardCharsets.UTF_8));
            at += size;
        }
        return buffer.array();
    }

    private static byte[] universal(int... cpus) {
        ByteBuffer buffer = ByteBuffer.allocate(8 + cpus.length * 20).putInt(0xCAFEBABE).putInt(cpus.length);
        for (int i = 0; i < cpus.length; i++) {
            buffer.putInt(8 + i * 20, cpus[i]);
        }
        return buffer.array();
    }

    private static URL entryUrl(Path jar, String entry) throws IOException {
        return URI.create("jar:" + jar.toUri() + "!/" + entry).toURL();
    }

    @Test
    void scoresKnownJarLayouts() {
        var linuxX64 = on(LINUX, X64);
        // LWJGL
        assertThat(linuxX64.score("linux/x64/org/lwjgl/liblwjgl.so")).isEqualTo(3);
        assertThat(linuxX64.score("linux/arm64/org/lwjgl/liblwjgl.so")).isEqualTo(-1);
        // JNA
        assertThat(linuxX64.score("com/sun/jna/linux-x86-64/libjnidispatch.so")).isEqualTo(3);
        assertThat(linuxX64.score("com/sun/jna/linux-x86/libjnidispatch.so")).isEqualTo(-1);
        assertThat(linuxX64.score("com/sun/jna/freebsd-x86-64/libjnidispatch.so")).isEqualTo(-1);
        // `zstd-jni`
        assertThat(linuxX64.score("linux/amd64/libzstd-jni-1.5.7-23.so")).isEqualTo(3);
        assertThat(linuxX64.score("libfoo.so")).isZero();
        assertThat(linuxX64.score("natives/x86_64/libfoo.so")).isEqualTo(1);

        assertThat(on(WINDOWS, X64).score("com/sun/jna/win32-x86-64/jnidispatch.dll")).isEqualTo(3);
        assertThat(on(WINDOWS, X86).score("com/sun/jna/win32-x86-64/jnidispatch.dll")).isEqualTo(-1);
        assertThat(on(MAC_OS, ARM64).score("com/sun/jna/darwin-aarch64/libjnidispatch.jnilib")).isEqualTo(3);
        assertThat(on(MAC_OS, X64).score("darwin/x86_64/libzstd-jni.dylib")).isEqualTo(3);
        assertThat(on(LINUX, ARM32).score("linux/arm32/org/lwjgl/liblwjgl.so")).isEqualTo(3);
        assertThat(on(LINUX, ARM32).score("linux/arm64/org/lwjgl/liblwjgl.so")).isEqualTo(-1);
    }

    @Test
    void readsBinaryHeaders() {
        var linuxX64 = on(LINUX, X64);
        assertThat(linuxX64.targets(elf(62))).isTrue();
        assertThat(linuxX64.targets(elf(183))).isFalse();
        assertThat(linuxX64.targets(elf(true, 62, 9))).isFalse();
        assertThat(on(FREE_BSD, X64).targets(elf(true, 62, 9))).isTrue();
        assertThat(on(LINUX, X86).targets(elf(false, 3, 0))).isTrue();
        assertThat(on(LINUX, ARM32).targets(elf(false, 40, 0))).isTrue();
        assertThat(on(LINUX, PPC64LE).targets(elf(21))).isTrue();
        assertThat(on(LINUX, RISCV64).targets(elf(243))).isTrue();
        assertThat(linuxX64.targets(pe(0x8664))).isFalse();

        assertThat(on(WINDOWS, X64).targets(pe(0x8664))).isTrue();
        assertThat(on(WINDOWS, ARM64).targets(pe(0x8664))).isFalse();
        assertThat(on(WINDOWS, ARM64).targets(pe(0xAA64))).isTrue();
        assertThat(on(WINDOWS, X86).targets(pe(0x014C))).isTrue();

        assertThat(on(MAC_OS, ARM64).targets(machO(0x0100000C))).isTrue();
        assertThat(on(MAC_OS, ARM64).targets(machO(0x01000007))).isFalse();
        assertThat(on(MAC_OS, X64).targets(universal(0x01000007, 0x0100000C))).isTrue();
        assertThat(on(MAC_OS, ARM64).targets(universal(0x01000007, 0x0100000C))).isTrue();
    }

    @Test
    void picksThisPlatformsEntryAndCopiesItsSiblings() throws IOException {
        Path jar = jar("fat.jar", Map.of("linux/x64/libfoo.so", elf(62), "linux/x64/libbar.so.1", elf(62),
                        "linux/arm64/libfoo.so", elf(183), "windows/x64/foo.dll", pe(0x8664)));

        Path foo = on(LINUX, X64, jar).resolve("foo", List.of());
        assertThat(foo).hasFileName("libfoo.so").hasBinaryContent(elf(62));
        assertThat(foo.resolveSibling("libbar.so.1")).exists();
        assertThat(on(LINUX, X64, jar).resolve("missing", List.of())).isNull();
        assertThat(on(LINUX, ARM64, jar).resolve("foo", List.of())).hasBinaryContent(elf(183)).isNotEqualTo(foo);
        assertThat(on(WINDOWS, X64, jar).resolve("foo", List.of())).hasFileName("foo.dll");
        assertThat(on(WINDOWS, ARM64, jar).resolve("foo", List.of())).isNull();
    }

    @Test
    void theCallersOwnBuildAnswersFirst() throws IOException {
        Path fits = jar("fits.jar", Map.of("linux/x64/libfoo.so", elf(62, "first.so")));
        Path own = jar("own.jar", Map.of("libfoo.so.1", elf(62, "own.so")));
        Path arm = jar("arm.jar", Map.of("libfoo.so", elf(183)));
        var linuxX64 = on(LINUX, X64, fits, own, arm);

        assertThat(linuxX64.resolve("foo", List.of(own))).hasBinaryContent(elf(62, "own.so"));
        assertThat(linuxX64.resolve("foo", List.of())).hasBinaryContent(elf(62, "first.so"));
        assertThat(linuxX64.resolve("foo", List.of(arm))).hasBinaryContent(elf(62, "first.so"));

        var unfit = on(LINUX, X64, arm);
        assertThat(unfit.resolve("foo", List.of(arm))).isNull();
        assertThat(unfit.missing("foo")).contains("arm.jar!/libfoo.so");
    }

    @Test
    void aLoadedLibraryBelongsToTheCallersLoader() throws Exception {
        boolean windows = Platform.current().operatingSystem().isWindows();
        NativeLibraries.add(List.of(Path.of(System.getProperty("java.home"), windows ? "bin" : "lib")));
        byte[] bytes = TestZips.bytes(Loads.class);
        Class<?> loads = new ClassLoader(NativeLibrariesTest.class.getClassLoader()) {

            Class<?> define() {
                return defineClass(Loads.class.getName(), bytes, 0, bytes.length);
            }

        }.define();

        // A JDK library no test loads
        Runnable caller = (Runnable) loads.getConstructor().newInstance();
        caller.run();
        caller.run();

        String path = NativeLibraries.find("rmi").toString();
        assertThatThrownBy(() -> System.load(path))
                .isInstanceOf(UnsatisfiedLinkError.class)
                .hasMessageContaining("already loaded in another classloader");
        assertThatThrownBy(() -> NativeLibraries.load("absent"))
                .isInstanceOf(UnsatisfiedLinkError.class)
                .hasMessageContaining("'absent'");
    }

    @Test
    void answersNativeResourcesWithFiles() throws IOException {
        Path jar = jar("lwjgl.jar", Map.of("linux/x64/org/lwjgl/liblwjgl.so", elf(62),
                        "linux/arm64/org/lwjgl/liblwjgl.so", elf(183)));
        var linuxX64 = on(LINUX, X64);
        Path copied = linuxX64.resolveResource("linux/x64/org/lwjgl/liblwjgl.so", entryUrl(jar,
                        "linux/x64/org/lwjgl/liblwjgl.so"));
        assertThat(copied).startsWith(dir.resolve("cache")).hasBinaryContent(elf(62));
        // Another platform's entry, or a directory's file, keeps its URL
        assertThat(linuxX64.resolveResource("linux/arm64/org/lwjgl/liblwjgl.so", entryUrl(jar,
                        "linux/arm64/org/lwjgl/liblwjgl.so"))).isNull();
        assertThat(linuxX64.resolveResource("liblwjgl.so", copied.toUri().toURL())).isNull();

        URL text = entryUrl(jar, "notes.txt");
        assertThat(NativeLibraries.resource("notes.txt", text)).isSameAs(text);
    }

    @Test
    void loadsWhatALibraryLinksFirst() throws IOException {
        Path jar = jar("chain.jar", Map.of("linux/x64/libfoo.so", elf(62, "libbar.so.1", "libc.so.6"),
                        "linux/x64/libbar.so.1", elf(62, "libbaz.so"), "linux/x64/libbaz.so", elf(62),
                        "linux/x64/libqux.so", elf(62, "libbar.so.1")));
        var linuxX64 = on(LINUX, X64, jar);
        linuxX64.resolve("foo", List.of());
        assertThat(preloaded).containsExactly("libbaz.so", "libbar.so.1");
        linuxX64.resolve("qux", List.of());
        assertThat(preloaded).containsExactly("libbaz.so", "libbar.so.1");
    }

    @Test
    void loadsADllsImportsFirstWhateverTheirCase() throws IOException {
        Path jar = jar("windows.jar", Map.of("windows/x64/foo.dll", pe(0x8664, "KERNEL32.dll", "bar.dll"),
                        "windows/x64/BAR.DLL", pe(0x8664)));
        on(WINDOWS, X64, jar).resolve("foo", List.of());
        assertThat(preloaded).containsExactly("BAR.DLL");
    }

    @Test
    void choosesTheBuildForThisCLibrary() throws IOException {
        Path jar = jar("libc.jar", Map.of("linux-x86_64/libfoo.so", elf(62, "libc.so.6"), "linux-x86_64-musl/libfoo.so",
                        elf(62, "libc.so"), "libqux.so", elf(62, "libc.musl-x86_64.so.1")));
        Path cache = dir.resolve("cache");
        assertThat(on(LINUX, X64, false, cache, jar).resolve("foo", List.of())).hasBinaryContent(elf(62, "libc.so.6"));
        assertThat(on(LINUX, X64, true, cache, jar).resolve("foo", List.of())).hasBinaryContent(elf(62, "libc.so"));
        assertThat(on(LINUX, X64, false, cache, jar).resolve("qux", List.of())).isNull();
        assertThat(on(LINUX, X64, true, cache, jar).resolve("qux", List.of())).isNotNull();
    }

    private NativeLibraries on(OperatingSystem os, Architecture arch, boolean musl, Path cache, Path... roots) {
        var platform = Platform.of(os, arch, musl ? LibC.MUSL : LibC.GLIBC);
        var libraries = new NativeLibraries(platform, Cache.instance(cache),
                path -> preloaded.add(path.getFileName().toString()));
        libraries.addRoots(List.of(roots));
        return libraries;
    }

    private NativeLibraries on(OperatingSystem os, Architecture arch, Path... roots) {
        return on(os, arch, false, dir.resolve("cache"), roots);
    }

    private Path jar(String name, Map<String, byte[]> entries) throws IOException {
        Path jar = dir.resolve(name);
        try (OutputStream out = Files.newOutputStream(jar); ZipOutputStream zip = new ZipOutputStream(out)) {
            for (var entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return jar;
    }

    public static class Loads implements Runnable {

        @Override
        public void run() {
            NativeLibraries.load("rmi");
        }

    }

}
