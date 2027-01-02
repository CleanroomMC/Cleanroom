/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.BytesWriter;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_CLASS;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.TAG_UTF8;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.u2;
import static com.cleanroommc.cleanroom.boot.util.RawClassReader.u4;

/**
 * The parts of a class that {@link ClassInfo#shape} records, cut from its bytes without parsing it. A skeleton holds
 * them in the class file's own encoding, so two classes have the same shape exactly when their skeletons are equal, and
 * a {@link ClassInfo} is only built for a class Mixin asks about.
 */
final class Shapes {

    private static final byte[][] ATTRIBUTES = Arrays.stream(new String[] {
                    "EnclosingMethod", "InnerClasses", "NestHost", "NestMembers", "Signature"
            })
            .map(name -> name.getBytes(StandardCharsets.US_ASCII))
            .toArray(byte[][]::new);

    private final byte[] in;
    private final int[] pool;
    private final BytesWriter out = new BytesWriter(512);

    private Shapes(byte[] in) {
        this.in = in;
        this.pool = new int[u2(in, 8)];
    }

    /**
     * @return null when the bytes aren't a class
     */
    static byte @Nullable [] skeleton(byte[] in) {
        try {
            return new Shapes(in).walk();
        } catch (IndexOutOfBoundsException | IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The same as {@link ClassInfo#shape} of the class the skeleton was cut from.
     */
    static ClassInfo read(byte[] skeleton) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(skeleton))) {
            int minor = in.readUnsignedShort();
            int major = in.readUnsignedShort();
            int access = in.readUnsignedShort();
            String name = in.readUTF();
            String superName = optional(in);
            ClassInfo.Header header = new ClassInfo.Header(name, access, major, minor, superName, names(in));
            List<ClassInfo.Member> fields = members(in);
            List<ClassInfo.Member> methods = members(in);
            String enclosing = optional(in);
            List<ClassInfo.InnerClass> inner = new ArrayList<>();
            for (int i = in.readUnsignedShort(); i > 0; i--) {
                String type = in.readUTF();
                String outer = optional(in);
                String simple = optional(in);
                inner.add(new ClassInfo.InnerClass(type, outer, simple, in.readUnsignedShort()));
            }
            String nestHost = optional(in);
            List<String> nestMembers = names(in);
            return new ClassInfo(header, optional(in), null, enclosing, null, List.copyOf(inner), nestHost, nestMembers,
                    List.of(), List.of(), List.of(), List.of(), fields, methods, false);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static @Nullable String optional(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static List<String> names(DataInputStream in) throws IOException {
        String[] names = new String[in.readUnsignedShort()];
        for (int i = 0; i < names.length; i++) {
            names[i] = in.readUTF();
        }
        return List.of(names);
    }

    private static List<ClassInfo.Member> members(DataInputStream in) throws IOException {
        ClassInfo.Member[] members = new ClassInfo.Member[in.readUnsignedShort()];
        for (int i = 0; i < members.length; i++) {
            // Shapes stay for the whole run, and names and descriptors repeat across classes
            members[i] = new ClassInfo.Member(in.readUnsignedShort(), in.readUTF().intern(), in.readUTF().intern(),
                    null, null, List.of(), List.of(), List.of(), List.of(), List.of(), false);
        }
        return List.of(members);
    }

    private byte[] walk() {
        int at = RawClassReader.indexPool(in, in.length, pool);
        if (at < 0) {
            throw new IllegalArgumentException("Not a class");
        }
        out.raw(in, 4, 4).raw(in, at, 2);
        type(u2(in, at + 2));
        optionalType(u2(in, at + 4));
        int interfaces = u2(in, at + 6);
        out.raw(in, at + 6, 2);
        at += 8;
        for (int i = 0; i < interfaces; i++,at += 2) {
            type(u2(in, at));
        }
        at = members(members(at));

        int[] found = new int[ATTRIBUTES.length];
        int count = u2(in, at);
        at += 2;
        for (int i = 0; i < count; i++) {
            int name = pool[u2(in, at)];
            for (int each = 0; each < ATTRIBUTES.length; each++) {
                if (found[each] == 0
                        && Arrays.equals(in, name + 3, name + 3 + u2(in, name + 1), ATTRIBUTES[each], 0,
                                ATTRIBUTES[each].length)) {
                    found[each] = at + 6;
                }
            }
            at = skip(at);
        }
        optionalType(found[0] == 0 ? 0 : u2(in, found[0]));
        int inner = found[1];
        int inners = inner == 0 ? 0 : u2(in, inner);
        out.int8(inners >>> 8).int8(inners);
        for (int i = 0, entry = inner + 2; i < inners; i++,entry += 8) {
            type(u2(in, entry));
            optionalType(u2(in, entry + 2));
            int simple = u2(in, entry + 4);
            if (simple == 0) {
                out.int8(0);
            } else {
                out.int8(1);
                utf(simple);
            }
            out.raw(in, entry + 6, 2);
        }
        optionalType(found[2] == 0 ? 0 : u2(in, found[2]));
        int members = found[3] == 0 ? 0 : u2(in, found[3]);
        out.int8(members >>> 8).int8(members);
        for (int i = 0; i < members; i++) {
            type(u2(in, found[3] + 2 + i * 2));
        }
        if (found[4] == 0) {
            out.int8(0);
        } else {
            out.int8(1);
            utf(u2(in, found[4]));
        }
        return out.toArray();
    }

    /**
     * Writes the fields or methods starting at {@code at}.
     *
     * @return the offset after them
     */
    private int members(int at) {
        int count = u2(in, at);
        out.raw(in, at, 2);
        at += 2;
        for (int i = 0; i < count; i++) {
            out.raw(in, at, 2);
            utf(u2(in, at + 2));
            utf(u2(in, at + 4));
            int attributes = u2(in, at + 6);
            at += 8;
            for (int each = 0; each < attributes; each++) {
                at = skip(at);
            }
        }
        return at;
    }

    private int skip(int attribute) {
        int length = u4(in, attribute + 2);
        if (length < 0 || length > in.length - attribute - 6) {
            throw new IllegalArgumentException("An attribute runs past the class");
        }
        return attribute + 6 + length;
    }

    private void optionalType(int index) {
        if (index == 0) {
            out.int8(0);
        } else {
            out.int8(1);
            type(index);
        }
    }

    private void type(int index) {
        utf(u2(in, entry(index, TAG_CLASS) + 1));
    }

    private void utf(int index) {
        int at = entry(index, TAG_UTF8);
        out.raw(in, at + 1, 2 + u2(in, at + 1));
    }

    private int entry(int index, int tag) {
        int at = pool[index];
        if (at == 0 || in[at] != tag) {
            throw new IllegalArgumentException("Constant " + index + " isn't of kind " + tag);
        }
        return at;
    }

}
