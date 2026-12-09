/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.boot.PrefixSet;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

import net.minecraft.launchwrapper.IClassNameTransformer;
import net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;
import net.minecraftforge.fml.common.asm.transformers.deobf.FMLRemappingAdapter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.cleanroommc.cleanroom.boot.util.RawClassReader.u2;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.u4;

/**
 * {@code cleanroom:rename}, Forge's rename, access transformers and registry delegate redirects in one ASM pass.
 * Nothing changes a method's stack or locals, the writer computes nothing and copies the reader's constant pool.
 */
public final class RenameStep implements ByteTransformer, IClassNameTransformer {

    private static final List<String> EXEMPT_LIBRARIES = List.of("com/google/", "com/mojang/", "joptsimple/",
            "io/netty/", "com/sun/", "com/ibm/", "paulscode/", "com/jcraft");
    private static final List<String> EXEMPT_DEV = List.of("net/minecraft/", "net/minecraftforge/",
            "com/cleanroommc/cleanroom/");
    private static final Map<String, FieldRedirect> REDIRECTS = FieldRedirect.FORGE
            .stream()
            .collect(Collectors.toUnmodifiableMap(FieldRedirect::target, Function.identity()));
    private static final boolean[] PRIMITIVES = table("BCDFIJSZV");
    private static final boolean[] DELIMITERS = table(";<>()[:.+-*^");
    private static final String WORLD = "net/minecraft/world/World";

    private final boolean deobfuscated;
    private final PrefixSet exempt;
    private final List<AccessRules> accessTransformers;

    /**
     * {@code null} until the remapper has mappings
     */
    private volatile @Nullable Mappings mappings;

    /**
     * @param deobfuscated whether the game runs on MCP names, so Minecraft and Forge are not renamed
     */
    public RenameStep(boolean deobfuscated, List<AccessRules> accessTransformers) {
        Index.get().ensureInitialized(Mappings.class);
        Index.get().ensureInitialized(Names.class);
        this.deobfuscated = deobfuscated;
        this.exempt = PrefixSet.of(deobfuscated
                        ? Stream.concat(EXEMPT_LIBRARIES.stream(), EXEMPT_DEV.stream()).toList()
                        : EXEMPT_LIBRARIES);
        this.accessTransformers = List.copyOf(accessTransformers);
    }

    private static boolean[] table(String chars) {
        boolean[] table = new boolean[256];
        chars.chars().forEach(c -> table[c] = true);
        return table;
    }

    private static boolean holds(byte[] bytes, int from, int to, char c) {
        for (int i = from; i < to; i++) {
            if (bytes[i] == c) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the offset of constant pool entry {@code index}
     */
    private static int entry(int[] entries, int count, int index) {
        return entries[Objects.checkIndex(index, count)];
    }

    /**
     * @param at the offset of a UTF-8 entry
     */
    private static boolean renames(Mappings mapped, byte[] bytes, int at) {
        return mapped.members.contains(bytes, at + 3, at + 3 + u2(bytes, at + 1));
    }

    /**
     * @param at         the offset of a UTF-8 entry holding a class name, or a descriptor or signature naming classes
     * @param descriptor whether the entry is a descriptor or signature, which names a class only with a ';'
     */
    private static boolean namesClass(Mappings mapped, byte[] bytes, int at, boolean descriptor) {
        int from = at + 3;
        int to = from + u2(bytes, at + 1);
        int start = from;
        for (int i = from; i <= to; i++) {
            if (i < to && !DELIMITERS[bytes[i] & 0xFF]) {
                continue;
            }
            // A method descriptor's parameters run together, as in "IZLnet/minecraft/world/World"
            for (int j = start; j < i; j++) {
                byte c = bytes[j];
                if ((j == start || c == 'L') && obfuscated(mapped, bytes, c == 'L' ? j + 1 : j, i)) {
                    // Looked for last, since few names match
                    return !descriptor || holds(bytes, from, to, ';');
                }
                if (c != 'L' && !PRIMITIVES[c & 0xFF]) {
                    break;
                }
            }
            start = i + 1;
        }
        return false;
    }

    private static boolean obfuscated(Mappings mapped, byte[] bytes, int from, int to) {
        int end = from;
        while (end < to && bytes[end] != '$') {
            if (bytes[end] == '/' && !mapped.packaged) {
                return false;
            }
            end++;
        }
        return end > from && mapped.classes.contains(bytes, from, end);
    }

    @Override
    public String id() {
        return "cleanroom:rename";
    }

    @Override
    public String signature() {
        String base = deobfuscated ? "deobfuscated" : "obfuscated";
        if (accessTransformers.isEmpty()) {
            return base;
        }
        List<String> rules = new ArrayList<>();
        for (AccessRules at : accessTransformers) {
            at.appendRules(rules);
        }
        if (rules.isEmpty()) {
            return base;
        }
        Collections.sort(rules);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String rule : rules) {
                md.update(rule.getBytes(StandardCharsets.UTF_8));
                md.update((byte) '\n');
            }
            return base + ":at:" + HexFormat.of().formatHex(md.digest(), 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    @Override
    public String remapClassName(String name) {
        String internal = name.replace('.', '/');
        String mapped = FMLDeobfuscatingRemapper.INSTANCE.map(internal);
        return mapped.equals(internal) ? name : mapped.replace('/', '.');
    }

    @Override
    public String unmapClassName(String name) {
        String internal = name.replace('.', '/');
        String unmapped = FMLDeobfuscatingRemapper.INSTANCE.unmap(internal);
        return unmapped.equals(internal) ? name : unmapped.replace('/', '.');
    }

    @Override
    public boolean handles(ClassTarget target) {
        String name = target.name();
        return !exempt.test(name) || REDIRECTS.containsKey(name) || transformsAccess(name);
    }

    @Override
    public byte[] transform(String className, byte[] bytes) {
        boolean renames = !exempt.test(className) && remaps(bytes);
        FieldRedirect redirect = REDIRECTS.get(className);
        if (!renames && redirect == null && !transformsAccess(className)) {
            return bytes;
        }
        String name = className.replace('/', '.');
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, 0);
        ClassNode node = redirect == null ? null : new ClassNode();
        ClassVisitor visitor = node == null ? writer : node;
        for (AccessRules at : accessTransformers.reversed()) {
            if (at.handles(name)) {
                visitor = at.visitor(name, visitor);
            }
        }
        if (renames) {
            visitor = new FMLRemappingAdapter(visitor);
        }
        reader.accept(visitor, 0);
        if (node != null) {
            redirect.redirect(node);
            node.accept(writer);
        }
        return writer.toByteArray();
    }

    private boolean transformsAccess(String internalName) {
        for (AccessRules at : accessTransformers) {
            if (at.targets(internalName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether FML's remapper would change anything. Mod classes name Minecraft by MCP class and SRG member names, which
     * the mappings only map to themselves, so a class whose constant pool holds no obfuscated name stays as it is.
     * String literals are left out, since their words can match short obfuscated names.
     * The class is read as raw bytes and nothing is allocated for a name of the production mappings.
     */
    private boolean remaps(byte[] bytes) {
        Mappings mapped = mappings();
        if (mapped == null) {
            return true;
        }
        try {
            int length = bytes.length;
            int[] entries = RawClassReader.scratchFor(bytes, length);
            int offset = RawClassReader.indexPool(bytes, length, entries);
            if (offset < 0) {
                return true;
            }
            int count = u2(bytes, 8);
            for (int entry = 1; entry < count; entry++) {
                int at = entries[entry];
                if (at == 0) {
                    continue;
                }
                boolean names = switch (bytes[at]) {
                    // Descriptors and signatures that name a class hold a ';', which local variable names never do
                    case RawClassReader.TAG_UTF8 -> namesClass(mapped, bytes, at, true);
                    case RawClassReader.TAG_CLASS ->
                            namesClass(mapped, bytes, entry(entries, count, u2(bytes, at + 1)), false);
                    case RawClassReader.TAG_NAME_AND_TYPE ->
                            renames(mapped, bytes, entry(entries, count, u2(bytes, at + 1)))
                                    || namesClass(mapped, bytes, entry(entries, count, u2(bytes, at + 3)), true);
                    case RawClassReader.TAG_METHOD_TYPE ->
                            namesClass(mapped, bytes, entry(entries, count, u2(bytes, at + 1)), true);
                    default -> false;
                };
                if (names) {
                    return true;
                }
            }
            offset += 8 + 2 * u2(bytes, offset + 6);
            // Fields, then methods
            for (int kind = 0; kind < 2; kind++) {
                int members = u2(bytes, offset);
                offset += 2;
                for (int member = 0; member < members; member++) {
                    if (renames(mapped, bytes, entry(entries, count, u2(bytes, offset + 2)))
                            || namesClass(mapped, bytes, entry(entries, count, u2(bytes, offset + 4)), true)) {
                        return true;
                    }
                    int attributes = u2(bytes, offset + 6);
                    offset += 8;
                    for (int attribute = 0; attribute < attributes; attribute++) {
                        offset += 6 + u4(bytes, offset + 2);
                    }
                }
            }
        } catch (IndexOutOfBoundsException e) {
            return true;
        }
        return false;
    }

    private @Nullable Mappings mappings() {
        Mappings current = mappings;
        if (current != null) {
            return current;
        }
        FMLDeobfuscatingRemapper remapper = FMLDeobfuscatingRemapper.INSTANCE;
        if (remapper.unmap(WORLD).equals(WORLD)) {
            return null;
        }
        ObjSet<String> classes = ObjSet.create();
        boolean packaged = false;
        for (String name : remapper.getObfedClasses()) {
            if (!remapper.map(name).equals(name)) {
                int inner = name.indexOf('$');
                String outer = inner < 0 ? name : name.substring(0, inner);
                packaged |= outer.indexOf('/') >= 0;
                classes.add(outer);
            }
        }
        // Threads that race here build equal mappings
        current = new Mappings(new Names("abcdefghijklmnopqrstuvwxyz", 3, classes.asSet()), packaged, new Names(
                        "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_", 2, remapper.getRenamedMemberNames()));
        mappings = current;
        return current;
    }

    /**
     * @param classes  obfuscated outer class names the mappings rename
     * @param packaged whether any of those has a package, else names with a package are never obfuscated
     * @param members  obfuscated member names the mappings rename
     */
    private record Mappings(Names classes, boolean packaged, Names members) { }

    /**
     * A fixed set of names looked up by their bytes. A name of at most {@code maxLength} characters of the alphabet,
     * which every name of the production mappings is, is one bit. Development mappings have others, kept as strings.
     */
    private static final class Names {

        private final byte[] digits = new byte[256];
        private final int radix;
        private final int maxLength;
        private final long[] bits;
        private final ObjSet<String> others = ObjSet.create();
        private final BitSet otherLengths = new BitSet();

        Names(String alphabet, int maxLength, Iterable<String> names) {
            this.radix = alphabet.length() + 1;
            this.maxLength = maxLength;
            for (int i = 0; i < alphabet.length(); i++) {
                digits[alphabet.charAt(i)] = (byte) (i + 1);
            }
            int size = 1;
            for (int i = 0; i < maxLength; i++) {
                size *= radix;
            }
            this.bits = new long[(size + 63) >>> 6];
            for (String name : names) {
                byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
                int index = index(bytes, 0, bytes.length);
                if (index > 0) {
                    bits[index >>> 6] |= 1L << index;
                } else {
                    others.add(name);
                    otherLengths.set(bytes.length);
                }
            }
        }

        boolean contains(byte[] bytes, int from, int to) {
            int index = index(bytes, from, to);
            if (index > 0) {
                return (bits[index >>> 6] & 1L << index) != 0;
            }
            return otherLengths.get(to - from)
                    && others.contains(new String(bytes, from, to - from, StandardCharsets.UTF_8));
        }

        /**
         * @return the bit of the name, which no other name of any length shares, or 0 when it has none
         */
        private int index(byte[] bytes, int from, int to) {
            if (to - from > maxLength) {
                return 0;
            }
            int index = 0;
            for (int i = from; i < to; i++) {
                int digit = digits[bytes[i] & 0xFF];
                if (digit == 0) {
                    return 0;
                }
                index = index * radix + digit;
            }
            return index;
        }

    }

}
