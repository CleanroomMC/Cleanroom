/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.scala.provider;

import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassView;
import com.cleanroommc.cleanroom.boot.transform.MemberView.AnnotationView;
import com.cleanroommc.cleanroom.boot.transform.TransformPlan;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Moves the top-level {@code scala} package inside Scala 2 pickles to {@code scala211}.
 * Pickles must agree with the rewritten bytecode and the relocated runtime.
 * Mods such as ForgeMultipart read their own pickles to find methods.
 */
public final class PickleRemapper {

    static final String SIGNATURE = "Lscala/reflect/ScalaSignature;";
    static final String LONG_SIGNATURE = "Lscala/reflect/ScalaLongSignature;";
    static final String LEGACY_SIGNATURE = "L" + ScalaRemapper.LEGACY_PACKAGE + "reflect/ScalaSignature;";
    static final String LEGACY_LONG_SIGNATURE = "L" + ScalaRemapper.LEGACY_PACKAGE + "reflect/ScalaLongSignature;";

    private static final byte[] SCALA = "scala".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SCALA_211 = "scala211".getBytes(StandardCharsets.US_ASCII);
    private static final int TERM_NAME = 1;
    private static final int TYPE_NAME = 2;
    private static final int EXT_REF = 9;
    private static final int EXT_MOD_CLASS_REF = 10;
    private static final int MAX_STRING = 65535;

    private PickleRemapper() { }

    /**
     * Inverse of scalac's {@code ByteCodecs.encode}, which packs bytes into 7-bit units,
     * then shifts each unit by one so that none or {@code 0x7f} is zero.
     */
    public static byte[] decode(String encoded) {
        byte[] bytes = new byte[encoded.length() * 7 / 8];
        int buffer = 0;
        int bits = 0;
        int j = 0;
        for (int i = 0; i < encoded.length(); i++) {
            int unit = encoded.charAt(i);
            buffer |= (unit == 0 ? 0x7F : unit - 1) << bits;
            bits += 7;
            if (bits >= 8) {
                if (j < bytes.length) {
                    bytes[j++] = (byte) buffer;
                }
                buffer >>>= 8;
                bits -= 8;
            }
        }
        return bytes;
    }

    public static String encode(byte[] bytes) {
        StringBuilder out = new StringBuilder((bytes.length * 8 + 6) / 7);
        int buffer = 0;
        int bits = 0;
        for (byte b : bytes) {
            buffer |= (b & 0xFF) << bits;
            bits += 8;
            while (bits >= 7) {
                out.append(unit(buffer & 0x7F));
                buffer >>>= 7;
                bits -= 7;
            }
        }
        if (bits > 0) {
            out.append(unit(buffer & 0x7F));
        }
        return out.toString();
    }

    /**
     * Top-level packages are external references without an owner.
     * Those named {@code scala} are pointed at new {@code scala211} name entries,
     * leaving the original names to any other entry that uses them.
     *
     * @return the relocated pickle, or null when it has no {@code scala} package
     */
    public static byte @Nullable [] relocate(byte[] pickle) {
        Reader in = new Reader(pickle);
        int major = in.nat();
        int minor = in.nat();
        int count = in.nat();
        int[] tags = new int[count];
        int[] starts = new int[count];
        int[] ends = new int[count];
        for (int i = 0; i < count; i++) {
            tags[i] = pickle[in.position++];
            int length = in.nat();
            starts[i] = in.position;
            in.position += length;
            ends[i] = in.position;
        }

        int[] relocated = new int[count];
        Arrays.fill(relocated, -1);
        int[] appended = new int[2];
        int added = 0;
        int termName = -1;
        int typeName = -1;
        for (int i = 0; i < count; i++) {
            if (tags[i] != EXT_REF && tags[i] != EXT_MOD_CLASS_REF) {
                continue;
            }
            Reader data = new Reader(pickle);
            data.position = starts[i];
            int name = data.nat();
            if (data.position != ends[i]
                    || name >= count
                    || !Arrays.equals(pickle, starts[name], ends[name], SCALA, 0, SCALA.length)) {
                continue;
            }
            if (tags[name] == TERM_NAME) {
                if (termName < 0) {
                    termName = count + added;
                    appended[added++] = TERM_NAME;
                }
                relocated[i] = termName;
            } else if (tags[name] == TYPE_NAME) {
                if (typeName < 0) {
                    typeName = count + added;
                    appended[added++] = TYPE_NAME;
                }
                relocated[i] = typeName;
            }
        }
        if (added == 0) {
            return null;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream(pickle.length + 32);
        writeNat(out, major);
        writeNat(out, minor);
        writeNat(out, count + added);
        for (int i = 0; i < count; i++) {
            if (relocated[i] >= 0) {
                ByteArrayOutputStream data = new ByteArrayOutputStream(4);
                writeNat(data, relocated[i]);
                writeEntry(out, tags[i], data.toByteArray());
            } else {
                writeEntry(out, tags[i], Arrays.copyOfRange(pickle, starts[i], ends[i]));
            }
        }
        for (int i = 0; i < added; i++) {
            writeEntry(out, appended[i], SCALA_211);
        }
        return out.toByteArray();
    }

    /**
     * Builds a {@link TransformPlan} that drops the remapped signature annotations and re-emits relocated versions
     * straight to the output class, bypassing string remapping.
     *
     * @return the plan, or {@code null} when the class carries no Scala signature annotation
     */
    static @Nullable TransformPlan buildAnnotationPlan(byte[] bytes) {
        ClassView view = ClassView.of(bytes);
        List<AnnotationView> found = findSignatures(view);
        if (found == null) {
            return null;
        }
        return TransformPlan.build(editor -> emitRelocated(found, editor));
    }

    static void applyAnnotations(ClassView view, ClassEditor editor) {
        List<AnnotationView> found = findSignatures(view);
        if (found != null) {
            emitRelocated(found, editor);
        }
    }

    private static @Nullable List<AnnotationView> findSignatures(ClassView view) {
        List<AnnotationView> found = null;
        for (AnnotationView ann : view.annotations()) {
            String desc = ann.descriptor();
            if (SIGNATURE.equals(desc) || LONG_SIGNATURE.equals(desc)) {
                if (found == null) {
                    found = new ArrayList<>(1);
                }
                found.add(ann);
            }
        }
        return found;
    }

    private static void emitRelocated(List<AnnotationView> signatures, ClassEditor editor) {
        editor.annotations(ann -> {
            ann.remove(LEGACY_SIGNATURE);
            ann.remove(LEGACY_LONG_SIGNATURE);
            for (AnnotationView sig : signatures) {
                Object rawBytes = sig.values().get("bytes");
                StringBuilder encoded = new StringBuilder();
                if (rawBytes instanceof List<?> chunks) {
                    for (Object chunk : chunks) {
                        encoded.append(chunk);
                    }
                } else if (rawBytes != null) {
                    encoded.append(rawBytes);
                }
                byte[] pickle;
                try {
                    pickle = encoded.isEmpty() ? null : relocate(decode(encoded.toString()));
                } catch (IndexOutOfBoundsException e) {
                    // Obfuscated?
                    pickle = null;
                }
                if (pickle != null) {
                    String reencoded = encode(pickle);
                    if (utf8Length(reencoded) <= MAX_STRING) {
                        ann.add(LEGACY_SIGNATURE, sig.visible(), Map.of("bytes", reencoded));
                    } else {
                        ann.add(LEGACY_LONG_SIGNATURE, sig.visible(), Map.of("bytes", splitChunks(reencoded)));
                    }
                } else {
                    String desc = SIGNATURE.equals(sig.descriptor()) ? LEGACY_SIGNATURE : LEGACY_LONG_SIGNATURE;
                    ann.add(desc, sig.visible(), sig.values());
                }
            }
        });
    }

    private static List<String> splitChunks(String encoded) {
        List<String> chunks = new ArrayList<>((encoded.length() / MAX_STRING) + 2);
        int start = 0;
        int length = 0;
        for (int i = 0; i < encoded.length(); i++) {
            int size = encoded.charAt(i) == 0 ? 2 : 1;
            if (length + size > MAX_STRING) {
                chunks.add(encoded.substring(start, i));
                start = i;
                length = 0;
            }
            length += size;
        }
        chunks.add(encoded.substring(start));
        return chunks;
    }

    private static char unit(int seven) {
        return (char) (seven == 0x7F ? 0 : seven + 1);
    }

    private static void writeEntry(ByteArrayOutputStream out, int tag, byte[] data) {
        out.write(tag);
        writeNat(out, data.length);
        out.writeBytes(data);
    }

    // Big-endian 7-bit groups, with the high bit set on all but the last
    private static void writeNat(ByteArrayOutputStream out, int value) {
        int shift = 28;
        while (shift > 0 && value >>> shift == 0) {
            shift -= 7;
        }
        for (; shift > 0; shift -= 7) {
            out.write(value >>> shift & 0x7F | 0x80);
        }
        out.write(value & 0x7F);
    }

    private static int utf8Length(String value) {
        int length = 0;
        for (int i = 0; i < value.length(); i++) {
            length += value.charAt(i) == 0 ? 2 : 1;
        }
        return length;
    }

    private static final class Reader {

        private final byte[] bytes;

        private int position;

        private Reader(byte[] bytes) {
            this.bytes = bytes;
        }

        private int nat() {
            int value = 0;
            int b;
            do {
                b = bytes[position++];
                value = (value << 7) + (b & 0x7F);
            } while ((b & 0x80) != 0);
            return value;
        }

    }

}
