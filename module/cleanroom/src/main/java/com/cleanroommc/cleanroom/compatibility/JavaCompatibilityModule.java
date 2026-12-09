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

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.config.CompatibilityConfig;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import zone.rong.imaginebreaker.Index;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

import java.lang.classfile.constantpool.PoolEntry;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.cleanroommc.cleanroom.boot.util.RawClassReader.EACH_BYTE;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.HIGH_BITS;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.LONGS;
import static com.cleanroommc.cleanroom.compatibility.CompatibilityTransformer.COMPATIBILITY_HOOKS;

/**
 * Rewrites Java 8 era bytecode that no longer works on current JDKs. It sees every class the launch class loader
 * defines, so {@link #scan} decides from the raw constant pool whether a class needs parsing at all.
 */
public final class JavaCompatibilityModule {

    static final int REFLECT_FIELDS = 1;
    static final int CLASS_LOADER_URLS = 1 << 1;
    static final int SCRIPT_ENGINE = 1 << 2;
    static final int MALFORMED_UUID = 1 << 3;
    static final int JAKARTA = 1 << 4;
    static final int SUN_REFLECTION = 1 << 5;
    static final int OSHI = 1 << 6;
    static final int CODE_SOURCE_URI = 1 << 7;
    static final int COMPUTE_IF_ABSENT = 1 << 8;
    static final int FUTURES_ADD_CALLBACK = 1 << 9;
    static final int TO_ARRAY_CAST = 1 << 10;
    static final int AWT = 1 << 11;
    static final int NASHORN = 1 << 12;
    static final int UNSAFE_CLASS_INIT = 1 << 13;
    static final int FIELD_MODIFIERS = 1 << 14;
    static final int THREAD_STOP = 1 << 15;

    private static final int REMAPS = JAKARTA | OSHI | NASHORN;
    private static final String AWT_HOOKS = "com/cleanroommc/cleanroom/compatibility/AwtHooks";
    private static final String DESKTOP = "java/awt/Desktop";
    private static final String OPTION_PANE = "javax/swing/JOptionPane";
    private static final String FILE_CHOOSER = "javax/swing/JFileChooser";
    private static final Set<String> TOOLKIT_METHODS = Set.of("getSystemClipboard", "getScreenSize", "getScreenInsets",
            "getScreenResolution", "getLockingKeyState");
    private static final Set<String> DESKTOP_METHODS = Set.of("isDesktopSupported", "getDesktop", "isSupported",
            "browse", "open", "edit", "mail", "browseFileDirectory");
    private static final Set<String> OPTION_PANE_METHODS = Set.of("showMessageDialog", "showConfirmDialog",
            "showOptionDialog");
    private static final Set<String> FILE_CHOOSER_METHODS = Set.of("showOpenDialog", "showSaveDialog", "showDialog");
    private static final String FIELD = "java/lang/reflect/Field";
    private static final String URL_CLASS_LOADER = "java/net/URLClassLoader";
    private static final String SCRIPT_ENGINE_MANAGER = "javax/script/ScriptEngineManager";
    private static final String SUN_REFLECTION_CLASS = "sun/reflect/Reflection";
    private static final String OSHI_SYSTEM_INFO = "oshi/SystemInfo";
    private static final String ENSURE_CLASS_INITIALIZED = "ensureClassInitialized";
    private static final String TO_ARRAY_DESC = "()[Ljava/lang/Object;";
    private static final String ADD_CALLBACK_DESC = "(Lcom/google/common/util/concurrent/ListenableFuture;Lcom/google/common/util/concurrent/FutureCallback;)V";
    private static final String COMPUTE_IF_ABSENT_DESC = "(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;";
    private static final String[] JAVAX_PACKAGES = {
            "xml/bind/", "xml/ws/", "ws/", "activation/", "soap/", "jws/", "inject/"
    };
    private static final byte[][] JAVAX_PACKAGE_BYTES = new byte[JAVAX_PACKAGES.length][];
    private static final byte[] OSHI_BYTES = OSHI_SYSTEM_INFO.getBytes(StandardCharsets.US_ASCII);
    private static final String JDK_NASHORN = "jdk/nashorn/";
    private static final String JDK_DYNALINK = "jdk/internal/dynalink/";
    private static final byte[] JDK_NASHORN_BYTES = JDK_NASHORN.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] JDK_DYNALINK_BYTES = JDK_DYNALINK.getBytes(StandardCharsets.US_ASCII);
    // Class.forName and class loader exclusions name them with dots
    private static final byte[] JDK_NASHORN_DOTTED = JDK_NASHORN.replace('/', '.').getBytes(StandardCharsets.US_ASCII);
    private static final byte[] JDK_DYNALINK_DOTTED = JDK_DYNALINK.replace('/', '.')
            .getBytes(StandardCharsets.US_ASCII);
    private static final String[] NEEDLES = {
            FIELD, "java/util/UUID", "fromString", "computeIfAbsent", "toArray", TO_ARRAY_DESC, URL_CLASS_LOADER,
            "getURLs", SCRIPT_ENGINE_MANAGER, SUN_REFLECTION_CLASS, ADD_CALLBACK_DESC, "java/security/CodeSource",
            "toURI", "java/io/File", "java/nio/file/FileSystems", OSHI_SYSTEM_INFO, "getSystemClipboard",
            "getScreenSize", "getScreenInsets", "getScreenResolution", "getLockingKeyState", DESKTOP, OPTION_PANE,
            FILE_CHOOSER, ENSURE_CLASS_INITIALIZED, "getDeclaredField", "modifiers", "java/lang/Thread", "stop"
    };
    private static final byte[][] NEEDLE_BYTES = new byte[NEEDLES.length][];
    private static final long N_FIELD = bits(FIELD);
    private static final long N_UUID = bits("java/util/UUID", "fromString");
    private static final long N_COMPUTE_IF_ABSENT = bits("computeIfAbsent");
    private static final long N_TO_ARRAY = bits("toArray", TO_ARRAY_DESC);
    private static final long N_CLASS_LOADER_URLS = bits(URL_CLASS_LOADER, "getURLs");
    private static final long N_SCRIPT_ENGINE = bits(SCRIPT_ENGINE_MANAGER);
    private static final long N_SUN_REFLECTION = bits(SUN_REFLECTION_CLASS);
    private static final long N_ADD_CALLBACK = bits(ADD_CALLBACK_DESC);
    private static final long N_CODE_SOURCE_URI = bits("java/security/CodeSource", "toURI", "java/io/File");
    private static final long N_FILE_SYSTEMS = bits("java/nio/file/FileSystems");
    private static final long N_OSHI = bits(OSHI_SYSTEM_INFO);
    private static final long N_UNSAFE_CLASS_INIT = bits(ENSURE_CLASS_INITIALIZED);
    private static final long N_FIELD_MODIFIERS = bits("getDeclaredField", "modifiers");
    private static final long N_THREAD_STOP = bits("java/lang/Thread", "stop");
    private static final long N_AWT = bits("getSystemClipboard", "getScreenSize", "getScreenInsets",
            "getScreenResolution", "getLockingKeyState", DESKTOP, OPTION_PANE, FILE_CHOOSER);
    // A javax name can sit anywhere inside a descriptor
    // Hence why entire strings need to be scanned
    private static final long N_JAVAX = 1L << NEEDLES.length;
    private static final long N_NASHORN = 1L << NEEDLES.length + 1;
    // "javax/" plus the shortest remapped package
    private static final int JAVAX_MIN_LENGTH = 9;
    // Where "x" sits in "javax/", "y" in "oshi/SystemInfo" and "k" in "jdk/", the letters the descriptor search looks for
    private static final int JAVAX_X = "javax/".indexOf('x');
    private static final int OSHI_Y = OSHI_SYSTEM_INFO.indexOf('y');
    private static final int JDK_K = "jdk/".indexOf('k');
    // The header contains the magic (u4), minor and major versions (u2 each), then the constant-pool count (u2)
    private static final int CONSTANT_POOL_COUNT_OFFSET = 8;
    private static final int CONSTANT_POOL_OFFSET = 10;
    /**
     * Maps a hash of a string's length, first & last byte to a needle index + 1.
     * Most CP strings are rejected on one table read.
     * The size is a power of two so the hash is masked rather than divided,
     * and that it is large enough that the needles never collide.
     */
    private static final int SLOT_COUNT = 1024;
    private static final byte[] NEEDLE_SLOTS = new byte[SLOT_COUNT];
    private static final ClassLoader OWN_LOADER = JavaCompatibilityModule.class.getClassLoader();
    /**
     * What {@link #OWN_LOADER}'s classes rename to
     */
    private static final Map<String, String> REMAPPED = new ConcurrentHashMap<>();
    private static final ThreadLocal<Boolean> TRANSFORMING = new ThreadLocal<>();

    private static int enabled = -1;

    static {
        for (int i = 0; i < NEEDLES.length; i++) {
            byte[] needle = NEEDLES[i].getBytes(StandardCharsets.US_ASCII);
            int slot = slot(needle.length, needle[0], needle[needle.length - 1]);
            if (NEEDLE_SLOTS[slot] != 0) {
                throw new IllegalStateException("Needle hash collision on " + NEEDLES[i]);
            }
            NEEDLE_BYTES[i] = needle;
            NEEDLE_SLOTS[slot] = (byte) (i + 1);
        }
        for (int i = 0; i < JAVAX_PACKAGES.length; i++) {
            JAVAX_PACKAGE_BYTES[i] = JAVAX_PACKAGES[i].getBytes(StandardCharsets.US_ASCII);
        }
    }

    private JavaCompatibilityModule() { }

    /**
     * The game loader's last byte step, which {@link #install} registers.
     */
    public static final ByteTransformer STEP = new ByteTransformer() {

        @Override
        public String id() {
            return "cleanroom:compatibility";
        }

        @Override
        public String signature() {
            return Integer.toString(enabled);
        }

        @Override
        public boolean ignoresExclusions() {
            return true;
        }

        @Override
        public boolean handles(ClassTarget target) {
            return enabled != 0
                    && !target.name().startsWith("com/cleanroommc/cleanroom/")
                    && (target.source() == null || !target.source().cleanroomMod());
        }

        @Override
        public byte[] transform(String className, byte[] bytes) {
            return JavaCompatibilityModule.transform(className.replace('/', '.'), bytes);
        }

    };

    public static void install(GameLoader loader) {
        if (CompatibilityConfig.reflectFields) {
            Index.get().enableFinalFieldMutation();
        }
        enabled = (CompatibilityConfig.reflectFields ? REFLECT_FIELDS : 0)
                | (CompatibilityConfig.classLoaderUrls ? CLASS_LOADER_URLS : 0)
                | (CompatibilityConfig.scriptEngine ? SCRIPT_ENGINE : 0)
                | (CompatibilityConfig.malformedUuid ? MALFORMED_UUID : 0) | (CompatibilityConfig.jakarta ? JAKARTA : 0)
                | (CompatibilityConfig.sunReflection ? SUN_REFLECTION : 0) | (CompatibilityConfig.oshi ? OSHI : 0)
                | (CompatibilityConfig.codeSourceUri ? CODE_SOURCE_URI : 0)
                | (CompatibilityConfig.computeIfAbsent ? COMPUTE_IF_ABSENT : 0)
                | (CompatibilityConfig.futuresAddCallback ? FUTURES_ADD_CALLBACK : 0)
                | (CompatibilityConfig.toArrayCast ? TO_ARRAY_CAST : 0)
                | (CompatibilityConfig.awt && CleanroomEnvironment.side().isClient() ? AWT : 0)
                | (CompatibilityConfig.nashorn ? NASHORN : 0)
                | (CompatibilityConfig.unsafeClassInit ? UNSAFE_CLASS_INIT : 0)
                | (CompatibilityConfig.fieldModifiers ? FIELD_MODIFIERS : 0)
                | (CompatibilityConfig.threadStop ? THREAD_STOP : 0);
        loader.register(STEP, ByteTransformer.Band.LAST, Integer.MAX_VALUE);
        PatchModules.install(loader);
    }

    public static byte[] transform(String name, byte[] bytes) {
        return transform(name, bytes, OWN_LOADER);
    }

    /**
     * @param loader the loader that defines the class, which keeps any {@code javax} class it holds itself
     */
    public static byte[] transform(String name, byte[] bytes, ClassLoader loader) {
        int fixes;
        try {
            fixes = scan(bytes) & enabled;
        } catch (ArrayIndexOutOfBoundsException e) {
            return bytes;
        }
        // Rewriting loads ASM and hook classes, which come back through here on the same thread
        if (fixes == 0 || TRANSFORMING.get() != null) {
            return bytes;
        }
        TRANSFORMING.set(Boolean.TRUE);
        try {
            ClassReader reader = new ClassReader(bytes);
            if ((fixes & REFLECT_FIELDS) != 0 && !accessesFields(reader, bytes)) {
                fixes &= ~REFLECT_FIELDS;
                if (fixes == 0) {
                    return bytes;
                }
            }
            ClassWriter writer = new ClassWriter(reader, 0);
            Fixer fixer = new Fixer(writer, fixes, loader);
            reader.accept((fixes & REMAPS) == 0 ? fixer : new ClassRemapper(fixer, new Renamer(fixer)), 0);
            return fixer.dirty ? writer.toByteArray() : bytes;
        } catch (Throwable t) {
            CleanroomLog.compatibility().error("Failed to apply compatibility fixes to {}", name, t);
            return bytes;
        } finally {
            TRANSFORMING.remove();
        }
    }

    /**
     * Walks the CP once and returns the fixes whose signatures all appear in it.
     * Each entry is an U1 tag followed by a body.
     */
    static int scan(byte[] bytes) {
        int entryCount = (bytes[CONSTANT_POOL_COUNT_OFFSET] & 0xFF) << 8 | bytes[CONSTANT_POOL_COUNT_OFFSET + 1] & 0xFF;
        int offset = CONSTANT_POOL_OFFSET;
        // A disabled remap counts as found
        long found = ((enabled & JAKARTA) == 0 ? N_JAVAX : 0) | ((enabled & OSHI) == 0 ? N_OSHI : 0)
                | ((enabled & NASHORN) == 0 ? N_NASHORN : 0);
        // CP starts at 1, nothing in 0
        for (int entry = 1; entry < entryCount; entry++) {
            switch (bytes[offset]) {
                case PoolEntry.TAG_UTF8 -> {
                    int length = (bytes[offset + 1] & 0xFF) << 8 | bytes[offset + 2] & 0xFF;
                    offset += 3;
                    int needle = NEEDLE_SLOTS[slot(length, bytes[offset], bytes[offset + length - 1])] - 1;
                    if (needle >= 0
                            && Arrays.equals(bytes, offset, offset + length, NEEDLE_BYTES[needle], 0,
                                    NEEDLE_BYTES[needle].length)) {
                        found |= 1L << needle;
                    }
                    // Stops searching once every remap is found or disabled
                    if ((~found & (N_JAVAX | N_OSHI | N_NASHORN)) != 0 && length >= JAVAX_MIN_LENGTH) {
                        // Remapped name is either the internal name or embedded in a descriptor or signature
                        found |= switch (bytes[offset]) {
                            case 'j' ->
                                    isJavaxPackage(bytes, offset + JAVAX_X, offset, offset + length)
                                            ? N_JAVAX
                                            : isNashorn(bytes, offset + JDK_K, offset, offset + length)
                                                    || isDottedNashorn(bytes, offset, offset + length)
                                                    ? N_NASHORN
                                                    : 0;
                            case '(', 'L', '[', '<' -> remappedNames(bytes, offset, offset + length);
                            default -> 0;
                        };
                    }
                    offset += length;
                }
                // Tag + 4 bytes, either a value or two U2 indexes
                case PoolEntry.TAG_INTEGER, PoolEntry.TAG_FLOAT, PoolEntry.TAG_FIELDREF, PoolEntry.TAG_METHODREF,
                        PoolEntry.TAG_INTERFACE_METHODREF, PoolEntry.TAG_NAME_AND_TYPE, PoolEntry.TAG_DYNAMIC,
                        PoolEntry.TAG_INVOKE_DYNAMIC -> offset += 5;
                // Tag + 8 bytes a.k.a two slotters
                case PoolEntry.TAG_LONG, PoolEntry.TAG_DOUBLE -> {
                    offset += 9;
                    entry++;
                }
                // Tag + an U2 index
                case PoolEntry.TAG_CLASS, PoolEntry.TAG_STRING, PoolEntry.TAG_METHOD_TYPE, PoolEntry.TAG_MODULE,
                        PoolEntry.TAG_PACKAGE -> offset += 3;
                // Tag + an U1 refkind and an U2 index
                case PoolEntry.TAG_METHOD_HANDLE -> offset += 4;
                default -> {
                    return 0;
                }
            }
        }
        int fixes = 0;
        if ((found & N_FIELD) == N_FIELD) {
            fixes |= REFLECT_FIELDS;
        }
        if ((found & N_UUID) == N_UUID) {
            fixes |= MALFORMED_UUID;
        }
        if ((found & N_COMPUTE_IF_ABSENT) == N_COMPUTE_IF_ABSENT) {
            fixes |= COMPUTE_IF_ABSENT;
        }
        if ((found & N_TO_ARRAY) == N_TO_ARRAY) {
            fixes |= TO_ARRAY_CAST;
        }
        if ((found & N_CLASS_LOADER_URLS) == N_CLASS_LOADER_URLS) {
            fixes |= CLASS_LOADER_URLS;
        }
        if ((found & N_SCRIPT_ENGINE) == N_SCRIPT_ENGINE) {
            fixes |= SCRIPT_ENGINE;
        }
        if ((found & N_SUN_REFLECTION) == N_SUN_REFLECTION) {
            fixes |= SUN_REFLECTION;
        }
        if ((found & N_ADD_CALLBACK) == N_ADD_CALLBACK) {
            fixes |= FUTURES_ADD_CALLBACK;
        }
        // All of the code source names, and no FileSystems
        if ((found & (N_CODE_SOURCE_URI | N_FILE_SYSTEMS)) == N_CODE_SOURCE_URI) {
            fixes |= CODE_SOURCE_URI;
        }
        if ((found & N_OSHI) == N_OSHI) {
            fixes |= OSHI;
        }
        if ((found & N_JAVAX) == N_JAVAX) {
            fixes |= JAKARTA;
        }
        if ((found & N_NASHORN) == N_NASHORN) {
            fixes |= NASHORN;
        }
        if ((found & N_UNSAFE_CLASS_INIT) == N_UNSAFE_CLASS_INIT) {
            fixes |= UNSAFE_CLASS_INIT;
        }
        if ((found & N_FIELD_MODIFIERS) == N_FIELD_MODIFIERS) {
            fixes |= FIELD_MODIFIERS;
        }
        if ((found & N_THREAD_STOP) == N_THREAD_STOP) {
            fixes |= THREAD_STOP;
        }
        // One AWT name is enough, where the fixes above need all of theirs
        if ((found & N_AWT) != 0) {
            fixes |= AWT;
        }
        return fixes;
    }

    private static long bits(String... needles) {
        long bits = 0;
        for (String needle : needles) {
            bits |= 1L << Arrays.asList(NEEDLES).indexOf(needle);
        }
        return bits;
    }

    private static int slot(int length, byte first, byte last) {
        return (length * 31 + first) * 31 + last & SLOT_COUNT - 1;
    }

    /**
     * Most classes that name {@link java.lang.reflect.Field} never call its accessors, so this resolves the
     * constant pool through ASM's own index and looks for a method reference that {@link Fixer} would redirect.
     */
    private static boolean accessesFields(ClassReader reader, byte[] bytes) {
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int entry = 1; entry < reader.getItemCount(); entry++) {
            // ASM gives the offset just past an entry's tag, or 0 for the unused slot after a 2 slotter
            int entryOffset = reader.getItem(entry);
            if (entryOffset == 0
                    || bytes[entryOffset - 1] != PoolEntry.TAG_METHODREF
                    || !FIELD.equals(reader.readClass(entryOffset, buffer))) {
                continue;
            }
            // A Methodref holds an U2 class index, U2 NameAndType index
            // Name => Descriptor
            int nameAndTypeOffset = reader.getItem(reader.readUnsignedShort(entryOffset + 2));
            String name = reader.readUTF8(nameAndTypeOffset, buffer);
            if ((name.startsWith("get") || name.startsWith("set"))
                    && reader.readUTF8(nameAndTypeOffset + 2, buffer).startsWith("(Ljava/lang/Object;")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Looks for remapped names inside a constant pool string of at least eight bytes. It tests eight bytes at a time
     * for the rarest letter of each name, the 'x' of "javax/", the 'y' of "oshi/SystemInfo" and the 'k' of "jdk/",
     * and only then compares the rest.
     *
     * @return the needle bits of the names found
     */
    private static long remappedNames(byte[] bytes, int from, int to) {
        long found = 0;
        int lastWord = to - Long.BYTES;
        for (int offset = from;; offset += Long.BYTES) {
            // Final word overlaps the previous one
            boolean finalWord = offset >= lastWord;
            if (finalWord) {
                offset = lastWord;
            }
            long word = (long) LONGS.get(bytes, offset);
            // XOR zeroes every byte that matches
            // Subtracting 1 from each byte then borrows into the high bit of exactly those zero bytes and bytes after a match
            // Full compare below rejects this
            long xs = word ^ EACH_BYTE * 'x';
            long ys = word ^ EACH_BYTE * 'y';
            long ks = word ^ EACH_BYTE * 'k';
            long candidates = ((xs - EACH_BYTE) & ~xs | (ys - EACH_BYTE) & ~ys | (ks - EACH_BYTE) & ~ks) & HIGH_BITS;
            while (candidates != 0) {
                int candidate = offset + (Long.numberOfTrailingZeros(candidates) >>> 3);
                if (isJavaxPackage(bytes, candidate, from, to)) {
                    found |= N_JAVAX;
                } else if (isOshi(bytes, candidate, from, to)) {
                    found |= N_OSHI;
                } else if (isNashorn(bytes, candidate, from, to)) {
                    found |= N_NASHORN;
                }
                candidates &= candidates - 1;
            }
            if (finalWord) {
                return found;
            }
        }
    }

    private static boolean isOshi(byte[] bytes, int candidate, int from, int to) {
        int start = candidate - OSHI_Y;
        return bytes[candidate] == 'y'
                && start >= from
                && start + OSHI_BYTES.length <= to
                && Arrays.equals(bytes, start, start + OSHI_BYTES.length, OSHI_BYTES, 0, OSHI_BYTES.length);
    }

    private static boolean isNashorn(byte[] bytes, int candidate, int from, int to) {
        int start = candidate - JDK_K;
        return bytes[candidate] == 'k'
                && start >= from
                && (startsWith(bytes, start, to, JDK_NASHORN_BYTES)
                        || startsWith(bytes, start, to, JDK_DYNALINK_BYTES));
    }

    private static boolean isDottedNashorn(byte[] bytes, int from, int to) {
        return startsWith(bytes, from, to, JDK_NASHORN_DOTTED) || startsWith(bytes, from, to, JDK_DYNALINK_DOTTED);
    }

    private static boolean startsWith(byte[] bytes, int start, int to, byte[] prefix) {
        return start + prefix.length <= to
                && Arrays.equals(bytes, start, start + prefix.length, prefix, 0, prefix.length);
    }

    private static boolean isJavaxPackage(byte[] bytes, int candidate, int from, int to) {
        if (candidate - JAVAX_X < from
                || candidate + 1 >= to
                || bytes[candidate] != 'x'
                || bytes[candidate + 1] != '/'
                || bytes[candidate - 4] != 'j'
                || bytes[candidate - 3] != 'a'
                || bytes[candidate - 2] != 'v'
                || bytes[candidate - 1] != 'a') {
            return false;
        }
        // The package name starts after "x/"
        int start = candidate + 2;
        for (byte[] pkg : JAVAX_PACKAGE_BYTES) {
            if (start + pkg.length <= to && Arrays.equals(bytes, start, start + pkg.length, pkg, 0, pkg.length)) {
                return true;
            }
        }
        return false;
    }

    private static String rename(String name, ClassLoader loader) {
        String renamed = null;
        if (name.startsWith(OSHI_SYSTEM_INFO)) {
            renamed = "oshi/ffm/" + name.substring("oshi/".length());
        } else if (name.startsWith(JDK_NASHORN)) {
            renamed = "org/openjdk/nashorn/" + name.substring(JDK_NASHORN.length());
        } else if (name.startsWith(JDK_DYNALINK)) {
            renamed = "jdk/dynalink/" + name.substring(JDK_DYNALINK.length());
        } else {
            for (String pkg : JAVAX_PACKAGES) {
                if (name.startsWith(pkg, "javax/".length())) {
                    renamed = "jakarta/" + name.substring("javax/".length());
                    break;
                }
            }
        }
        // A mod that ships the old class itself keeps using it
        if (renamed == null || loader.getResource(name + ".class") != null) {
            return name;
        }
        return renamed;
    }

    private static final class Renamer extends Remapper {

        private final Fixer fixer;

        Renamer(Fixer fixer) {
            super(Opcodes.ASM9);
            this.fixer = fixer;
        }

        @Override
        public String map(String name) {
            int fix;
            if (name.startsWith("javax/")) {
                fix = JAKARTA;
            } else if (name.startsWith(OSHI_SYSTEM_INFO)) {
                fix = OSHI;
            } else if (name.startsWith(JDK_NASHORN) || name.startsWith(JDK_DYNALINK)) {
                fix = NASHORN;
            } else {
                return name;
            }
            if ((this.fixer.fixes & fix) == 0) {
                return name;
            }
            String renamed = this.fixer.loader == OWN_LOADER
                    ? REMAPPED.computeIfAbsent(name, own -> rename(own, OWN_LOADER))
                    : rename(name, this.fixer.loader);
            if (!renamed.equals(name)) {
                this.fixer.dirty = true;
            }
            return renamed;
        }

    }

    private static final class Fixer extends ClassVisitor {

        final ClassLoader loader;

        int fixes;
        boolean dirty;

        Fixer(ClassVisitor visitor, int fixes, ClassLoader loader) {
            super(Opcodes.ASM9, visitor);
            this.fixes = fixes;
            this.loader = loader;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaces) {
            if (SCRIPT_ENGINE_MANAGER.equals(superName)) {
                this.fixes &= ~SCRIPT_ENGINE;
            }
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor visitor = super.visitMethod(access, name, descriptor, signature, exceptions);
            // Nashorn also renames string constants, which only the method fixer sees
            return visitor == null || (this.fixes & (~REMAPS | NASHORN)) == 0
                    ? visitor
                    : new MethodFixer(visitor, this);
        }

    }

    /**
     * Two fixes span a pair of adjacent instructions.
     * The first of the pair is held back until the next instruction shows if the pair is complete.
     */
    private static final class MethodFixer extends MethodVisitor {

        private static final int NONE = 0;
        private static final int TO_ARRAY = 1;
        private static final int URL_CLASS_LOADER_CAST = 2;

        private final Fixer fixer;
        private final int fixes;

        private int held;
        private int heldOpcode;
        private String heldOwner;
        private boolean heldInterface;
        private boolean grewStack;

        MethodFixer(MethodVisitor visitor, Fixer fixer) {
            super(Opcodes.ASM9, visitor);
            this.fixer = fixer;
            this.fixes = fixer.fixes;
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            // Only a cast to an array of objects or of arrays has a toArray(T[]) form
            // Such as [Ljava/lang/String; or [[I
            // The element type is what follows the leading '['
            if (this.held == TO_ARRAY
                    && opcode == Opcodes.CHECKCAST
                    && type.length() > 2
                    && type.charAt(0) == '['
                    && (type.charAt(1) == 'L' || type.charAt(1) == '[')) {
                this.held = NONE;
                this.fixer.dirty = true;
                this.grewStack = true;
                super.visitInsn(Opcodes.ICONST_0);
                super.visitTypeInsn(Opcodes.ANEWARRAY, Type.getType(type.substring(1)).getInternalName());
                super.visitMethodInsn(this.heldOpcode, this.heldOwner, "toArray",
                        "([Ljava/lang/Object;)[Ljava/lang/Object;", this.heldInterface);
                super.visitTypeInsn(opcode, type);
                return;
            }
            release();
            if (opcode == Opcodes.CHECKCAST && (this.fixes & CLASS_LOADER_URLS) != 0 && type.equals(URL_CLASS_LOADER)) {
                this.held = URL_CLASS_LOADER_CAST;
            } else if (opcode == Opcodes.NEW
                    && (this.fixes & SCRIPT_ENGINE) != 0
                    && type.equals(SCRIPT_ENGINE_MANAGER)) {
                this.fixer.dirty = true;
                super.visitTypeInsn(opcode, "com/cleanroommc/cleanroom/scripting/CleanroomScriptEngineManager");
            } else {
                super.visitTypeInsn(opcode, type);
            }
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (this.held == URL_CLASS_LOADER_CAST
                    && opcode == Opcodes.INVOKEVIRTUAL
                    && owner.equals(URL_CLASS_LOADER)
                    && name.equals("getURLs")) {
                this.held = NONE;
                hook(COMPATIBILITY_HOOKS, "getURLs", "(Ljava/lang/ClassLoader;)[Ljava/net/URL;");
                return;
            }
            release();
            int fixes = this.fixes;
            switch (owner) {
                case FIELD -> {
                    if ((fixes & REFLECT_FIELDS) != 0
                            && descriptor.startsWith("(Ljava/lang/Object;")
                            && (name.startsWith("get") || name.startsWith("set"))) {
                        hook(COMPATIBILITY_HOOKS, name, "(Ljava/lang/reflect/Field;" + descriptor.substring(1));
                        return;
                    }
                }
                case "java/util/UUID" -> {
                    if ((fixes & MALFORMED_UUID) != 0 && name.equals("fromString")) {
                        hook(COMPATIBILITY_HOOKS, name, descriptor);
                        return;
                    }
                }
                case "java/util/Map", "java/util/HashMap" -> {
                    // The hook would send a super call back to the override it came from
                    if ((fixes & COMPUTE_IF_ABSENT) != 0
                            && opcode != Opcodes.INVOKESPECIAL
                            && name.equals("computeIfAbsent")
                            && descriptor.equals(COMPUTE_IF_ABSENT_DESC)) {
                        hook(COMPATIBILITY_HOOKS, name, "(Ljava/util/Map;" + descriptor.substring(1));
                        return;
                    }
                }
                case "com/google/common/util/concurrent/Futures" -> {
                    if ((fixes & FUTURES_ADD_CALLBACK) != 0
                            && name.equals("addCallback")
                            && descriptor.equals(ADD_CALLBACK_DESC)) {
                        hook(COMPATIBILITY_HOOKS, name, descriptor);
                        return;
                    }
                }
                case SCRIPT_ENGINE_MANAGER -> {
                    if ((fixes & SCRIPT_ENGINE) != 0 && name.equals("<init>")) {
                        this.fixer.dirty = true;
                        super.visitMethodInsn(opcode,
                                "com/cleanroommc/cleanroom/scripting/CleanroomScriptEngineManager", name, descriptor,
                                false);
                        return;
                    }
                }
                case SUN_REFLECTION_CLASS -> {
                    if ((fixes & SUN_REFLECTION) != 0) {
                        this.fixer.dirty = true;
                        super.visitMethodInsn(opcode, "com/cleanroommc/cleanroom/compatibility/SunReflection", name,
                                descriptor, false);
                        return;
                    }
                }
                case "java/lang/Class" -> {
                    if ((fixes & FIELD_MODIFIERS) != 0 && name.equals("getDeclaredField")) {
                        hook(COMPATIBILITY_HOOKS, name,
                                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;");
                        return;
                    }
                }
                case "java/lang/Thread" -> {
                    if ((fixes & THREAD_STOP) != 0 && name.equals("stop") && descriptor.equals("()V")) {
                        hook(COMPATIBILITY_HOOKS, name, "(Ljava/lang/Thread;)V");
                        return;
                    }
                }
                case "sun/misc/Unsafe" -> {
                    if ((fixes & UNSAFE_CLASS_INIT) != 0 && name.equals(ENSURE_CLASS_INITIALIZED)) {
                        hook(COMPATIBILITY_HOOKS, name, "(Lsun/misc/Unsafe;Ljava/lang/Class;)V");
                        return;
                    }
                }
                case "java/net/URL" -> {
                    if ((fixes & CODE_SOURCE_URI) != 0 && name.equals("toURI")) {
                        hook(COMPATIBILITY_HOOKS, name, "(Ljava/net/URL;)Ljava/net/URI;");
                        return;
                    }
                }
                case "java/awt/Toolkit" -> {
                    if ((fixes & AWT) != 0 && TOOLKIT_METHODS.contains(name)) {
                        hook(AWT_HOOKS, name, "(Ljava/awt/Toolkit;" + descriptor.substring(1));
                        return;
                    }
                }
                case DESKTOP -> {
                    if ((fixes & AWT) != 0 && DESKTOP_METHODS.contains(name)) {
                        hook(AWT_HOOKS, name,
                                opcode == Opcodes.INVOKESTATIC
                                        ? descriptor
                                        : "(L" + DESKTOP + ';' + descriptor.substring(1));
                        return;
                    }
                }
                case FILE_CHOOSER -> {
                    if ((fixes & AWT) != 0 && FILE_CHOOSER_METHODS.contains(name)) {
                        hook(AWT_HOOKS, name, "(L" + FILE_CHOOSER + ';' + descriptor.substring(1));
                        return;
                    }
                }
                case OPTION_PANE -> {
                    if ((fixes & AWT) != 0 && OPTION_PANE_METHODS.contains(name)) {
                        hook(AWT_HOOKS, name, descriptor);
                        return;
                    }
                }
                default -> { }
            }
            if ((fixes & TO_ARRAY_CAST) != 0
                    && name.equals("toArray")
                    && descriptor.equals(TO_ARRAY_DESC)
                    && owner.startsWith("java/util/")
                    && !owner.startsWith("java/util/stream/")) {
                this.held = TO_ARRAY;
                this.heldOpcode = opcode;
                this.heldOwner = owner;
                this.heldInterface = isInterface;
                return;
            }
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            release();
            super.visitMaxs(this.grewStack ? maxStack + 1 : maxStack, maxLocals);
        }

        @Override
        public void visitInsn(int opcode) {
            release();
            super.visitInsn(opcode);
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            release();
            super.visitIntInsn(opcode, operand);
        }

        @Override
        public void visitVarInsn(int opcode, int varIndex) {
            release();
            super.visitVarInsn(opcode, varIndex);
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            release();
            super.visitFieldInsn(opcode, owner, name, descriptor);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                Object... bootstrapMethodArguments) {
            release();
            super.visitInvokeDynamicInsn(name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            release();
            super.visitJumpInsn(opcode, label);
        }

        @Override
        public void visitLabel(Label label) {
            release();
            super.visitLabel(label);
        }

        @Override
        public void visitLdcInsn(Object value) {
            release();
            if ((this.fixes & NASHORN) != 0
                    && value instanceof String string
                    && (string.startsWith("jdk.nashorn.") || string.startsWith("jdk.internal.dynalink."))) {
                String renamed = rename(string.replace('.', '/'), this.fixer.loader).replace('/', '.');
                if (!renamed.equals(string)) {
                    this.fixer.dirty = true;
                    value = renamed;
                }
            }
            super.visitLdcInsn(value);
        }

        @Override
        public void visitIincInsn(int varIndex, int increment) {
            release();
            super.visitIincInsn(varIndex, increment);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            release();
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            release();
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            release();
            super.visitMultiANewArrayInsn(descriptor, numDimensions);
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
            release();
            super.visitFrame(type, numLocal, local, numStack, stack);
        }

        @Override
        public AnnotationVisitor visitInsnAnnotation(int typeRef, TypePath typePath, String descriptor,
                boolean visible) {
            release();
            return super.visitInsnAnnotation(typeRef, typePath, descriptor, visible);
        }

        private void release() {
            int held = this.held;
            if (held == NONE) {
                return;
            }
            this.held = NONE;
            if (held == TO_ARRAY) {
                super.visitMethodInsn(this.heldOpcode, this.heldOwner, "toArray", TO_ARRAY_DESC, this.heldInterface);
            } else {
                super.visitTypeInsn(Opcodes.CHECKCAST, URL_CLASS_LOADER);
            }
        }

        private void hook(String owner, String name, String descriptor) {
            this.fixer.dirty = true;
            super.visitMethodInsn(Opcodes.INVOKESTATIC, owner, name, descriptor, false);
        }

    }

}
