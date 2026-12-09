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
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Digests;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.cleanroom.util.Walk;
import com.cleanroommc.cleanroom.util.ZipEntries;
import com.cleanroommc.platformutils.Architecture;
import com.cleanroommc.platformutils.LibC;
import com.cleanroommc.platformutils.OperatingSystem;
import com.cleanroommc.platformutils.Platform;
import com.cleanroommc.vectra.api.list.longs.LongList;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjOrderedSet;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

/**
 * Finds and loads the native libraries that mods and libraries ship, so none has to extract its own.
 * A mod calls {@link #load} in place of {@link System#loadLibrary}, or {@link #find} for the file alone.
 * {@code name} is what {@link System#loadLibrary} takes, such as {@code lwjgl} for {@code liblwjgl.so}.
 * <p>
 * The jars and directories of the launch and the game sources are searched, the caller's own first.
 * Cleanroom's class loaders answer {@link ClassLoader#findLibrary} from here, and answer a native file's resource with a
 * {@code file:} URL, which libraries that look up their own natives load in place.
 * <p>
 * An entry is a candidate when its file name is the library under this OS's naming, its binary header targets this
 * JVM's OS and architecture, its path names no other platform, and on Linux it doesn't link a C library this JVM lacks.
 * A directory's file is used where it is. A jar's is copied to a cache with the other natives of its directory,
 * because an OS loads a library only from a file.
 * <p>
 * The natives beside a library that it links against are loaded before it is handed out.
 * Windows doesn't look in a DLL's own directory, and a Linux library may not set {@code $ORIGIN}.
 * <p>
 * The library loader defines this package, so every loader shares one index.
 * The library loader's own package can't link here, so {@code Boot} hands it {@link #path} and {@link #resource}.
 */
public final class NativeLibraries {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final int HEADER_BYTES = 4096;
    private static final int ELF_MAGIC = 0x7F454C46;
    private static final long PT_LOAD = 1;
    private static final long PT_DYNAMIC = 2;
    private static final Pattern VERSIONED_SO = Pattern.compile("\\.so(\\.\\d+)+$");
    private static final Pattern MUSL = Pattern.compile("(^|[/_.-])musl([/_.-]|$)");
    private static final Obj2ObjOrderedMap<String, OperatingSystem> OS_ALIASES = aliases(Map.ofEntries(Map.entry(
                    OperatingSystem.WINDOWS, List.of("windows", "win", "win32", "win64")),
            Map.entry(OperatingSystem.MAC_OS, List.of("macos", "macosx", "osx", "darwin", "mac")), Map.entry(
                    OperatingSystem.LINUX, List.of("linux")),
            Map.entry(OperatingSystem.FREE_BSD, List.of("freebsd"))));
    private static final Obj2ObjOrderedMap<String, Architecture> ARCH_ALIASES = aliases(Map.ofEntries(Map.entry(
                    Architecture.X64, List.of("x64", "amd64", "x86_64", "x86-64")),
            Map.entry(Architecture.X86, List.of("x86", "i386", "i486", "i586", "i686")), Map.entry(Architecture.ARM64,
                    List.of("arm64", "aarch64")),
            Map.entry(Architecture.ARM32, List.of("arm32", "arm", "armhf", "armv7", "armv7l")), Map.entry(
                    Architecture.PPC64LE, List.of("ppc64le")),
            Map.entry(Architecture.RISCV64, List.of("riscv64"))));

    private final OperatingSystem os;
    private final Architecture arch;
    private final boolean musl;
    private final boolean supported;
    private final Cache cache;
    private final Consumer<Path> preloader;
    private final ObjOrderedSet<Path> roots = ObjSet.linked();
    private final ObjSet<Path> indexed = ObjSet.create();
    private final Obj2ObjMap<String, List<Entry>> byName = Obj2ObjMap.create();
    private final Obj2IntMap<Entry> ranks = Obj2IntMap.create();
    private final Obj2ObjMap<Path, ZipFile> zips = Obj2ObjMap.create();
    private final Obj2ObjMap<String, Path> found = Obj2ObjMap.create();
    private final ObjSet<Path> preloaded = ObjSet.create();

    /**
     * @param preloader loads a library a handed-out one links against
     */
    NativeLibraries(Platform platform, Cache cache, Consumer<Path> preloader) {
        this.os = platform.operatingSystem();
        this.arch = platform.architecture();
        this.musl = platform.libC() == LibC.MUSL;
        this.supported = OS_ALIASES.containsValue(os) && ARCH_ALIASES.containsValue(arch);
        this.cache = cache;
        this.preloader = preloader;
    }

    /**
     * Adds jars and directories to search.
     */
    public static void add(Collection<Path> roots) {
        Current.INSTANCE.addRoots(roots);
    }

    /**
     * The library's file for this platform, copied out of its jar when it is in one. The calling class's own mod is
     * searched first, then everything else.
     *
     * @return null when nothing ships the library for this platform
     */
    public static @Nullable Path find(String name) {
        return Current.INSTANCE.resolve(name, roots(WALKER.getCallerClass()));
    }

    /**
     * Loads the library {@link #find} answers, for the native methods of the calling class and the others of its class
     * loader. Loading it again does nothing.
     *
     * @throws UnsatisfiedLinkError when nothing ships the library for this platform, or the OS can't load it
     */
    public static void load(String name) {
        Class<?> caller = WALKER.getCallerClass();
        Path path = Current.INSTANCE.resolve(name, roots(caller));
        if (path == null) {
            throw new UnsatisfiedLinkError(Current.INSTANCE.missing(name));
        }
        try {
            // The JVM binds a library to the loader of the class that calls System.load
            MethodHandle load = Index.get()
                    .trustedLookup()
                    .in(caller)
                    .findStatic(System.class, "load", MethodType.methodType(void.class, String.class));
            load.invokeExact(path.toString());
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@link #find} without a caller, for the class loaders.
     */
    public static @Nullable String path(String name) {
        Path path = Current.INSTANCE.resolve(name, List.of());
        return path == null ? null : path.toString();
    }

    /**
     * {@code url}, the resource {@code name}, as a {@code file:} URL when it is a native library for this platform.
     * A jar entry is copied out first. LWJGL loads a file URL in place, and JNA does too.
     */
    public static @Nullable URL resource(String name, @Nullable URL url) {
        // Every resource lookup passes through here, so the platform is only consulted for a native's name
        if (url == null || !nativeLike(name)) {
            return url;
        }
        Path path = Current.INSTANCE.resolveResource(name, url);
        try {
            return path == null ? url : path.toUri().toURL();
        } catch (MalformedURLException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Where {@code type}'s mod or library lies, empty when no source holds it.
     */
    private static List<Path> roots(Class<?> type) {
        SourceIndex index = SourceIndex.current();
        SourceScan scan = index == null ? null : index.source(type);
        return scan == null ? List.of() : scan.source().paths();
    }

    private static boolean nativeLike(String name) {
        return endsWithIgnoreCase(name, ".dll")
                || endsWithIgnoreCase(name, ".so")
                || endsWithIgnoreCase(name, ".dylib")
                || endsWithIgnoreCase(name, ".jnilib")
                || containsIgnoreCase(name, ".so.") && VERSIONED_SO.matcher(name.toLowerCase(Locale.ROOT)).find();
    }

    private static boolean endsWithIgnoreCase(String value, String suffix) {
        int len = suffix.length();
        return value.length() >= len && value.regionMatches(true, value.length() - len, suffix, 0, len);
    }

    private static boolean containsIgnoreCase(String value, String needle) {
        int max = value.length() - needle.length();
        for (int i = 0; i <= max; i++) {
            if (value.regionMatches(true, i, needle, 0, needle.length())) {
                return true;
            }
        }
        return false;
    }

    private static String directory(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    private static String fileName(String name) {
        return name.substring(name.lastIndexOf('/') + 1);
    }

    /**
     * Whether {@code buffer} holds an ELF binary, leaving the buffer in its byte order.
     */
    private static boolean elf(ByteBuffer buffer) {
        if (buffer.limit() < 52 || buffer.order(ByteOrder.BIG_ENDIAN).getInt(0) != ELF_MAGIC) {
            return false;
        }
        buffer.order(buffer.get(5) == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        return true;
    }

    /**
     * Each program header as {@code {type, offset, address, file size}}.
     */
    private static List<long[]> programHeaders(ByteBuffer buffer) {
        boolean wide = buffer.get(4) == 2;
        long table = wide ? buffer.getLong(32) : buffer.getInt(28) & 0xFFFFFFFFL;
        int size = buffer.getShort(wide ? 54 : 42) & 0xFFFF;
        int count = buffer.getShort(wide ? 56 : 44) & 0xFFFF;
        List<long[]> headers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int at = Math.toIntExact(table + (long) i * size);
            headers.add(wide
                            ? new long[] {
                                    buffer.getInt(at), buffer.getLong(at + 8), buffer.getLong(at + 16),
                                    buffer.getLong(at + 32)
                            }
                            : new long[] {
                                    buffer.getInt(at), buffer.getInt(at + 4) & 0xFFFFFFFFL,
                                    buffer.getInt(at + 8) & 0xFFFFFFFFL, buffer.getInt(at + 16) & 0xFFFFFFFFL
                            });
        }
        return headers;
    }

    private static List<String> elfNeeded(ByteBuffer buffer) {
        if (!elf(buffer)) {
            return List.of();
        }
        boolean wide = buffer.get(4) == 2;
        List<long[]> loads = new ArrayList<>();
        long[] dynamic = null;
        for (long[] header : programHeaders(buffer)) {
            if (header[0] == PT_LOAD) {
                loads.add(header);
            } else if (header[0] == PT_DYNAMIC) {
                dynamic = header;
            }
        }
        if (dynamic == null) {
            return List.of();
        }
        int entrySize = wide ? 16 : 8;
        LongList needed = LongList.create();
        long strings = -1;
        for (long at = dynamic[1]; at + entrySize <= dynamic[1] + dynamic[3]; at += entrySize) {
            int offset = Math.toIntExact(at);
            long tag = wide ? buffer.getLong(offset) : buffer.getInt(offset);
            long value = wide ? buffer.getLong(offset + 8) : buffer.getInt(offset + 4) & 0xFFFFFFFFL;
            if (tag == 0) {
                break;
            }
            if (tag == 1) {
                needed.add(value);
            } else if (tag == 5) {
                strings = value;
            }
        }
        // DT_STRTAB is an address, so the load segment holding it maps it to a file offset
        for (long[] load : loads) {
            if (strings >= load[2] && strings < load[2] + load[3]) {
                long table = strings - load[2] + load[1];
                return needed.longStream().mapToObj(at -> cString(buffer, Math.toIntExact(table + at))).toList();
            }
        }
        return List.of();
    }

    private static List<String> peImports(ByteBuffer buffer) {
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        if (buffer.limit() < 0x40 || buffer.getShort(0) != 0x5A4D) {
            return List.of();
        }
        int coff = buffer.getInt(0x3C) + 4;
        int sections = buffer.getShort(coff + 2) & 0xFFFF;
        int optional = coff + 20;
        int sectionTable = optional + (buffer.getShort(coff + 16) & 0xFFFF);
        int directories = optional + (buffer.getShort(optional) == 0x20B ? 112 : 96);
        int directoryCount = buffer.getInt(directories - 4);
        List<String> names = new ArrayList<>();
        // Import descriptors are 20 bytes with the name at 12, delay-load ones 32 bytes with the name at 4
        if (directoryCount > 1) {
            imports(buffer, sectionTable, sections, buffer.getInt(directories + 8), 20, 12, names);
        }
        if (directoryCount > 13) {
            imports(buffer, sectionTable, sections, buffer.getInt(directories + 13 * 8), 32, 4, names);
        }
        return names;
    }

    private static void imports(ByteBuffer buffer, int sectionTable, int sections, int rva, int stride, int nameAt,
            List<String> into) {
        if (rva == 0) {
            return;
        }
        for (int at = fileOffset(buffer, sectionTable, sections, rva);; at += stride) {
            int name = buffer.getInt(at + nameAt);
            if (name == 0) {
                return;
            }
            into.add(cString(buffer, fileOffset(buffer, sectionTable, sections, name)));
        }
    }

    private static int fileOffset(ByteBuffer buffer, int sectionTable, int sections, int rva) {
        for (int i = 0; i < sections; i++) {
            int section = sectionTable + i * 40;
            int address = buffer.getInt(section + 12);
            int size = Math.max(buffer.getInt(section + 8), buffer.getInt(section + 16));
            if (Integer.compareUnsigned(rva - address, size) < 0) {
                return rva - address + buffer.getInt(section + 20);
            }
        }
        throw new IndexOutOfBoundsException("RVA " + rva + " is in no section");
    }

    private static String cString(ByteBuffer buffer, int at) {
        int end = at;
        while (buffer.get(end) != 0) {
            end++;
        }
        byte[] bytes = new byte[end - at];
        buffer.get(at, bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /**
     * Longest alias first, so {@code x86-64} is taken before {@code x86} and {@code arm64} before {@code arm}.
     */
    private static <E extends Enum<E>> Obj2ObjOrderedMap<String, E> aliases(Map<E, List<String>> aliasesOf) {
        Obj2ObjMap<String, E> all = Obj2ObjMap.create();
        aliasesOf.forEach((value, aliases) -> aliases.forEach(alias -> all.put(alias, value)));
        Obj2ObjOrderedMap<String, E> ordered = Obj2ObjMap.linked();
        all.keyStream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .forEach(alias -> ordered.put(alias, all.get(alias)));
        return ordered;
    }

    /**
     * The values whose aliases appear in {@code path} as whole words, split on {@code / - _ .}.
     */
    private static <E extends Enum<E>> Set<E> mentioned(String path, Obj2ObjOrderedMap<String, E> aliases,
            Set<E> into) {
        StringBuilder text = new StringBuilder("/").append(path.toLowerCase(Locale.ROOT)).append('/');
        aliases.forEach((alias, value) -> {
            for (int at = text.indexOf(alias); at >= 0; at = text.indexOf(alias, at + 1)) {
                if (boundary(text.charAt(at - 1)) && boundary(text.charAt(at + alias.length()))) {
                    into.add(value);
                    for (int i = at; i < at + alias.length(); i++) {
                        text.setCharAt(i, '/');
                    }
                }
            }
        });
        return into;
    }

    private static boolean boundary(char c) {
        return c == '/' || c == '-' || c == '_' || c == '.';
    }

    synchronized void addRoots(Collection<Path> paths) {
        for (Path path : paths) {
            if (Files.exists(path)) {
                roots.add(path.toAbsolutePath().normalize());
            }
        }
    }

    /**
     * @param first the jars and directories that answer ahead of every other
     */
    synchronized @Nullable Path resolve(String name, Collection<Path> first) {
        if (!supported) {
            return null;
        }
        if (!first.isEmpty()) {
            ObjSet<Path> within = ObjSet.create();
            first.forEach(path -> within.add(path.toAbsolutePath().normalize()));
            Path own = resolve(name, entry -> within.contains(entry.root()));
            if (own != null) {
                return own;
            }
        }
        Path cached = found.get(name);
        if (cached != null) {
            return cached;
        }
        Path path = resolve(name, _ -> true);
        if (path != null) {
            found.put(name, path);
        }
        return path;
    }

    private @Nullable Path resolve(String name, Predicate<Entry> filter) {
        try {
            index();
            for (String file : fileNames(name)) {
                Path path = best(file, filter);
                if (path != null) {
                    return path;
                }
            }
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not resolve native library " + name, e);
        }
    }

    /**
     * Why {@link #resolve} answers null, naming the files that don't fit this platform.
     */
    synchronized String missing(String name) {
        List<String> files = fileNames(name);
        List<String> others = files.stream()
                .flatMap(file -> candidates(file, _ -> true).stream())
                .map(entry -> entry.root().getFileName() + "!/" + entry.name())
                .toList();
        return "No native library '" + name + "' for " + os + " " + arch + ". "
                + (others.isEmpty() ? "Nothing ships any of " + files : "These don't fit this platform: " + others);
    }

    /**
     * @return the file {@code url} should become, or null to keep it
     */
    synchronized Path resolveResource(String name, URL url) {
        if (!supported || !isNative(fileName(name))) {
            return null;
        }
        try {
            switch (url.getProtocol()) {
                case "file" -> {
                    // A directory's file is loaded where it is, so only what it links against needs loading first
                    Path file = Path.of(url.toURI());
                    try (InputStream in = Files.newInputStream(file)) {
                        if (targets(in.readNBytes(HEADER_BYTES))) {
                            preload(file);
                        }
                    }
                    return null;
                }
                case "jar" -> {
                    String spec = url.toString();
                    Path jar = Path.of(new URI(spec.substring("jar:".length(), spec.lastIndexOf("!/"))))
                            .toAbsolutePath()
                            .normalize();
                    addRoots(List.of(jar));
                    index();
                    for (Entry entry : byName.getOrDefault(key(fileName(name)), List.of())) {
                        if (entry.root().equals(jar) && entry.name().equals(name)) {
                            if (rank(entry) < 0) {
                                return null;
                            }
                            Path path = materialise(entry);
                            preload(path);
                            return path;
                        }
                    }
                    return null;
                }
                default -> {
                    return null;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not resolve native resource " + name, e);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * How well {@code name}'s path matches this platform, or -1 when it names only other platforms.
     * A path naming no platform scores 0, as a per-platform jar's entries often do.
     */
    int score(String name) {
        String path = directory(name);
        Set<OperatingSystem> oses = mentioned(path, OS_ALIASES, EnumSet.noneOf(OperatingSystem.class));
        Set<Architecture> arches = mentioned(path, ARCH_ALIASES, EnumSet.noneOf(Architecture.class));
        if (!oses.isEmpty() && !oses.contains(os) || !arches.isEmpty() && !arches.contains(arch)) {
            return -1;
        }
        return (oses.contains(os) ? 2 : 0) + (arches.contains(arch) ? 1 : 0);
    }

    /**
     * Whether a binary's header targets this OS and architecture, read as ELF, PE or Mach-O by the OS.
     */
    boolean targets(byte[] header) {
        ByteBuffer buffer = ByteBuffer.wrap(header);
        return switch (os) {
            case WINDOWS -> peMachine(buffer);
            case MAC_OS -> machOSlice(buffer) >= 0;
            default -> elfMachine(buffer);
        };
    }

    /**
     * The file names {@code name} may take on this OS, best first.
     * Versioned shared objects are matched apart, after these.
     */
    private List<String> fileNames(String name) {
        return switch (os) {
            case WINDOWS -> List.of(name + ".dll", "lib" + name + ".dll");
            case MAC_OS ->
                    List.of("lib" + name + ".dylib", "lib" + name + ".jnilib", name + ".dylib", "lib" + name + ".so");
            default -> List.of("lib" + name + ".so", name + ".so");
        };
    }

    /**
     * The file names of the libraries a binary links against, from its PE imports, ELF {@code DT_NEEDED} or Mach-O load commands.
     */
    private List<String> needed(ByteBuffer buffer) {
        try {
            return switch (os) {
                case WINDOWS -> peImports(buffer);
                case MAC_OS -> machODylibs(buffer);
                default -> elfNeeded(buffer);
            };
        } catch (IndexOutOfBoundsException | ArithmeticException e) {
            // A malformed binary links nothing worth loading first, and the OS reports it when it is loaded itself
            return List.of();
        }
    }

    private List<String> needed(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file); Arena arena = Arena.ofConfined()) {
            return needed(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size(), arena).asByteBuffer());
        }
    }

    private @Nullable Path best(String file, Predicate<Entry> filter) throws IOException {
        Entry best = null;
        int bestRank = -1;
        // Strictly greater, so a tie keeps the classpath order
        for (Entry entry : candidates(file, filter)) {
            int rank = rank(entry);
            if (rank > bestRank) {
                best = entry;
                bestRank = rank;
            }
        }
        if (best == null) {
            return null;
        }
        Path path = materialise(best);
        preload(path);
        return path;
    }

    private boolean isNative(String file) {
        return switch (os) {
            case WINDOWS -> file.toLowerCase(Locale.ROOT).endsWith(".dll");
            case MAC_OS -> file.endsWith(".dylib") || file.endsWith(".jnilib") || file.endsWith(".so");
            default -> file.endsWith(".so") || VERSIONED_SO.matcher(file).find();
        };
    }

    private String key(String file) {
        // Windows file names are case-insensitive, so a jar's FOO.DLL is foo.dll
        return os.isWindows() ? file.toLowerCase(Locale.ROOT) : file;
    }

    private void index() throws IOException {
        for (Path root : roots) {
            if (!indexed.add(root)) {
                continue;
            }
            if (Files.isDirectory(root)) {
                try (Stream<Path> files = Walk.walk(root)) {
                    files.filter(file -> Files.isRegularFile(file) && isNative(file.getFileName().toString()))
                            .forEach(file -> add(new Entry(root, root.relativize(file).toString().replace('\\', '/'),
                                    true, -1, -1)));
                }
            } else {
                // Closed again, so only jars whose natives are read stay open
                try (ZipFile zip = new ZipFile(root.toFile())) {
                    zip.stream()
                            .filter(entry -> !entry.isDirectory() && isNative(fileName(entry.getName())))
                            .forEach(entry -> add(new Entry(root, entry.getName(), false, entry.getCrc(),
                                    entry.getSize())));
                } catch (IOException e) {
                    CleanroomLog.bedrock().warn("No native library loads from {}, because it can't be read", root, e);
                }
            }
        }
    }

    private void add(Entry entry) {
        byName.computeIfAbsent(key(fileName(entry.name())), _ -> new ArrayList<>()).add(entry);
    }

    private List<Entry> candidates(String file, Predicate<Entry> filter) {
        List<Entry> entries = byName.getOrDefault(key(file), List.of()).stream().filter(filter).toList();
        if (!entries.isEmpty() || os.isWindows() || !file.endsWith(".so")) {
            return entries;
        }
        // `libfoo.so.1` answers `libfoo.so` when nothing ships the unversioned name
        List<Entry> versioned = new ArrayList<>();
        byName.forEach((other, list) -> {
            if (other.startsWith(file + ".") && VERSIONED_SO.matcher(other).find()) {
                list.stream().filter(filter).forEach(versioned::add);
            }
        });
        return versioned;
    }

    /**
     * How well {@code entry} fits this platform, or -1 when it can't load here.
     */
    private int rank(Entry entry) throws IOException {
        int known = ranks.getOrDefault(entry, Integer.MIN_VALUE);
        if (known == Integer.MIN_VALUE) {
            known = computeRank(entry);
            ranks.put(entry, known);
        }
        return known;
    }

    private int computeRank(Entry entry) throws IOException {
        int score = score(entry.name());
        if (score < 0 || !targets(read(entry, HEADER_BYTES))) {
            return -1;
        }
        if (os.isLinux() || os == OperatingSystem.FREE_BSD) {
            LibC libc = libc(entry);
            // FreeBSD's own C library is libc.so.7, and a Linux build its header doesn't brand still links glibc or musl
            if (os == OperatingSystem.FREE_BSD && libc != LibC.UNKNOWN) {
                return -1;
            }
            if (libc == LibC.MUSL) {
                return musl ? score + 4 : -1;
            }
        }
        return score;
    }

    /**
     * The Linux C library an ELF library is built for, by its path or what it links, or unknown for neither.
     * A glibc build stays a candidate on musl, which may run it through a compatibility layer.
     */
    private LibC libc(Entry entry) throws IOException {
        if (MUSL.matcher(directory(entry.name()).toLowerCase(Locale.ROOT)).find()) {
            return LibC.MUSL;
        }
        for (String library : needed(ByteBuffer.wrap(read(entry, ZipEntries.MAX_BYTES)))) {
            if (library.startsWith("libc.musl-") || library.equals("libc.so")) {
                return LibC.MUSL;
            }
            if (library.equals("libc.so.6")) {
                return LibC.GLIBC;
            }
        }
        return LibC.UNKNOWN;
    }

    private byte[] read(Entry entry, int limit) throws IOException {
        try (InputStream in = entry.directory()
                ? Files.newInputStream(entry.root().resolve(entry.name()))
                : zip(entry.root()).getInputStream(zip(entry.root()).getEntry(entry.name()))) {
            return in.readNBytes(limit);
        }
    }

    /**
     * Opened on the first read and kept, as the class loaders keep the same jars open for the run.
     */
    private ZipFile zip(Path jar) throws IOException {
        ZipFile zip = zips.get(jar);
        if (zip == null) {
            zip = new ZipFile(jar.toFile());
            zips.put(jar, zip);
        }
        return zip;
    }

    private Path materialise(Entry entry) throws IOException {
        return entry.directory() ? entry.root().resolve(entry.name()) : extract(entry);
    }

    /**
     * Copies {@code entry} with the other natives of its jar directory that load here into one directory named after
     * their contents, so launches and instances share it and a changed jar gets a new one.
     */
    private Path extract(Entry entry) throws IOException {
        String directory = directory(entry.name());
        List<Entry> group = new ArrayList<>();
        for (List<Entry> list : byName.asMap().values()) {
            for (Entry other : list) {
                if (other.root().equals(entry.root())
                        && directory(other.name()).equals(directory)
                        && rank(other) >= 0) {
                    group.add(other);
                }
            }
        }
        group.sort(Comparator.comparing(Entry::name));
        MessageDigest digest = Digests.sha256();
        for (Entry member : group) {
            digest.update((fileName(member.name()) + ':' + member.crc() + ':' + member.size()
                    + '\n').getBytes(StandardCharsets.UTF_8));
        }
        String key = HexFormat.of().formatHex(digest.digest(), 0, 12);
        ZipFile zip = zip(entry.root());
        Path out = null;
        for (Entry member : group) {
            Path file = cache.store(key, fileName(member.name()), member.size(), member.crc(),
                    () -> zip.getInputStream(zip.getEntry(member.name())));
            if (member.equals(entry)) {
                out = file;
            }
        }
        return Objects.requireNonNull(out);
    }

    /**
     * Loads the natives beside {@code file} that it links against, the ones they link against first.
     * A library an OS has loaded answers a later link to its name, wherever the later library sits.
     */
    private void preload(Path file) throws IOException {
        Obj2ObjMap<String, Path> siblings = Obj2ObjMap.create();
        try (Stream<Path> list = Files.list(file.getParent())) {
            list.filter(path -> isNative(path.getFileName().toString()))
                    .forEach(path -> siblings.put(key(path.getFileName().toString()), path));
        }
        preload(file, siblings);
    }

    private void preload(Path file, Obj2ObjMap<String, Path> siblings) throws IOException {
        for (String library : needed(file)) {
            Path sibling = siblings.get(key(library));
            if (sibling != null && !sibling.equals(file) && preloaded.add(sibling)) {
                preload(sibling, siblings);
                preloader.accept(sibling);
            }
        }
    }

    private boolean elfMachine(ByteBuffer buffer) {
        if (!elf(buffer)) {
            return false;
        }
        boolean wide = buffer.get(4) == 2;
        boolean little = buffer.order() == ByteOrder.LITTLE_ENDIAN;
        int abi = buffer.get(7);
        int machine = buffer.getShort(18) & 0xFFFF;
        boolean matches = switch (arch) {
            case X64 -> wide && machine == 62;
            case X86 -> !wide && machine == 3;
            case ARM64 -> wide && machine == 183;
            case ARM32 -> !wide && machine == 40;
            case PPC64LE -> wide && little && machine == 21;
            case RISCV64 -> wide && machine == 243;
            default -> false;
        };
        // FreeBSD brands its binaries with ABI 9, though some keep 0
        // Linux uses 0 or 3
        return matches && (os == OperatingSystem.FREE_BSD ? abi == 9 || abi == 0 : abi != 9);
    }

    private boolean peMachine(ByteBuffer buffer) {
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        if (buffer.limit() < 0x40 || buffer.getShort(0) != 0x5A4D) {
            return false;
        }
        int offset = buffer.getInt(0x3C);
        if (offset < 0 || offset + 6 > buffer.limit() || buffer.getInt(offset) != 0x00004550) {
            return false;
        }
        int machine = buffer.getShort(offset + 4) & 0xFFFF;
        return switch (arch) {
            case X64 -> machine == 0x8664;
            case X86 -> machine == 0x014C;
            case ARM64 -> machine == 0xAA64;
            case ARM32 -> machine == 0x01C4;
            default -> false;
        };
    }

    /**
     * The offset of the 64-bit Mach-O image for this architecture, thin or inside a universal binary, or -1.
     */
    private int machOSlice(ByteBuffer buffer) {
        int cpu = switch (arch) {
            case X64 -> 0x01000007;
            case ARM64 -> 0x0100000C;
            default -> -1;
        };
        if (cpu < 0 || buffer.limit() < 8) {
            return -1;
        }
        int magic = buffer.order(ByteOrder.BIG_ENDIAN).getInt(0);
        if (magic == 0xCFFAEDFE) {
            return buffer.order(ByteOrder.LITTLE_ENDIAN).getInt(4) == cpu ? 0 : -1;
        }
        // Universal binaries list each slice's CPU and offset, which is 64-bit in the 0xCAFEBABF form
        int stride = magic == 0xCAFEBABE ? 20 : magic == 0xCAFEBABF ? 32 : 0;
        if (stride == 0) {
            return -1;
        }
        int slices = buffer.getInt(4);
        for (int i = 0, at = 8; i < slices && at + stride <= buffer.limit(); i++,at += stride) {
            if (buffer.getInt(at) == cpu) {
                return stride == 20 ? buffer.getInt(at + 8) : Math.toIntExact(buffer.getLong(at + 8));
            }
        }
        return -1;
    }

    private List<String> machODylibs(ByteBuffer buffer) {
        int slice = machOSlice(buffer);
        if (slice < 0 || buffer.order(ByteOrder.BIG_ENDIAN).getInt(slice) != 0xCFFAEDFE) {
            return List.of();
        }
        buffer.order(ByteOrder.LITTLE_ENDIAN);
        int commands = buffer.getInt(slice + 16);
        List<String> names = new ArrayList<>();
        for (int i = 0, at = slice + 32; i < commands; i++) {
            int command = buffer.getInt(at);
            int size = buffer.getInt(at + 4);
            // LC_LOAD_DYLIB, LC_LOAD_WEAK_DYLIB, LC_REEXPORT_DYLIB and LC_LOAD_UPWARD_DYLIB
            if (command == 0xC || command == 0x80000018 || command == 0x8000001F || command == 0x80000023) {
                names.add(fileName(cString(buffer, at + buffer.getInt(at + 8))));
            }
            if (size <= 0) {
                break;
            }
            at += size;
        }
        return names;
    }

    /**
     * @param directory whether {@code root} is a directory, whose files are used in place
     */
    private record Entry(Path root, String name, boolean directory, long crc, long size) implements Named { }

    /**
     * Built on the first native lookup rather than when a loader first asks for any resource.
     */
    private static final class Current {

        static final NativeLibraries INSTANCE;

        static {
            INSTANCE = new NativeLibraries(Platform.current(), Cache.global().namespace("natives"), Current::preload);
        }

        /**
         * Through FFM rather than {@link System#load}, which would bind the library to this loader and refuse it to the
         * loader that later loads it for its own native methods.
         */
        private static void preload(Path library) {
            try {
                SymbolLookup.libraryLookup(library, Arena.global());
            } catch (IllegalArgumentException e) {
                // A dependency that can't load fails again, with the OS's reason, when the library needing it loads
            }
        }

    }

}
