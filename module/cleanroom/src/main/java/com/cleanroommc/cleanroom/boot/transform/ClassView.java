/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.boot.transform.MemberView.AnnotationView;
import com.cleanroommc.cleanroom.boot.transform.MemberView.FieldView;
import com.cleanroommc.cleanroom.boot.transform.MemberView.MethodView;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Lazy, zero-parse-friendly read-only view of a JVM class file backed directly by its raw bytes.
 * Header fields are decoded in one pass; member lists, annotations, and method bytecode are decoded only when queried.
 */
public final class ClassView implements Named {

    private final byte[] bytes;
    private final int length;
    private final int majorVersion;
    private final int minorVersion;
    private final int flags;
    private final String name;
    private final @Nullable String superName;
    private final List<String> interfaces;
    private final int fieldsOffset;
    private final int methodsOffset;
    private final int classAttrsOffset;

    private @Nullable ConstantPoolView pool;
    private @Nullable List<FieldView> fields;
    private @Nullable List<MethodView> methods;
    private @Nullable List<AnnotationView> annotations;

    private ClassView(byte[] bytes, int length, int majorVersion, int minorVersion, int flags, String name,
            @Nullable String superName, List<String> interfaces, int fieldsOffset, int methodsOffset,
            int classAttrsOffset) {
        this.bytes = bytes;
        this.length = length;
        this.majorVersion = majorVersion;
        this.minorVersion = minorVersion;
        this.flags = flags;
        this.name = name;
        this.superName = superName;
        this.interfaces = interfaces;
        this.fieldsOffset = fieldsOffset;
        this.methodsOffset = methodsOffset;
        this.classAttrsOffset = classAttrsOffset;
    }

    /**
     * Builds a lazy {@link ClassView} over raw class bytes.
     *
     * @throws IllegalArgumentException if the class header is malformed
     */
    public static ClassView of(byte[] bytes) {
        return of(bytes, bytes.length);
    }

    public static ClassView of(byte[] bytes, int length) {
        int[] offsets = RawClassReader.scratchFor(bytes, length);
        int pos = RawClassReader.indexPool(bytes, length, offsets);
        if (pos < 0 || pos + 8 > length) {
            throw new IllegalArgumentException("Malformed class header");
        }
        int cpCount = RawClassReader.u2(bytes, 8);
        int minor = RawClassReader.u2(bytes, 4);
        int major = RawClassReader.u2(bytes, 6);
        int flags = RawClassReader.u2(bytes, pos);
        int thisIdx = RawClassReader.u2(bytes, pos + 2);
        int superIdx = RawClassReader.u2(bytes, pos + 4);
        int ifaceCount = RawClassReader.u2(bytes, pos + 6);
        String name = RawClassReader.readClassName(bytes, offsets, cpCount, thisIdx);
        if (name == null) {
            throw new IllegalArgumentException("Malformed this_class entry");
        }
        String superName = superIdx == 0 ? null : RawClassReader.readClassName(bytes, offsets, cpCount, superIdx);
        pos += 8;
        if (pos + ifaceCount * 2 > length) {
            throw new IllegalArgumentException("Truncated interfaces table");
        }
        List<String> ifaces = ifaceCount == 0 ? List.of() : new ArrayList<>(ifaceCount);
        for (int i = 0; i < ifaceCount; i++) {
            String iface = RawClassReader.readClassName(bytes, offsets, cpCount, RawClassReader.u2(bytes, pos));
            if (iface == null) {
                throw new IllegalArgumentException("Malformed interface entry");
            }
            ifaces.add(iface);
            pos += 2;
        }
        int fieldsOff = pos;
        int methodsOff = skipMembers(bytes, length, fieldsOff);
        if (methodsOff < 0) {
            throw new IllegalArgumentException("Malformed fields table");
        }
        int attrsOff = skipMembers(bytes, length, methodsOff);
        if (attrsOff < 0) {
            throw new IllegalArgumentException("Malformed methods table");
        }
        return new ClassView(bytes, length, major, minor, flags, name, superName,
                ifaceCount == 0 ? List.of() : Collections.unmodifiableList(ifaces), fieldsOff, methodsOff, attrsOff);
    }

    private static int skipMembers(byte[] bytes, int length, int pos) {
        if (pos + 2 > length) {
            return -1;
        }
        int count = RawClassReader.u2(bytes, pos);
        pos += 2;
        for (int i = 0; i < count; i++) {
            if (pos + 8 > length) {
                return -1;
            }
            pos = RawClassReader.skipAttributes(bytes, length, pos + 6);
            if (pos < 0) {
                return -1;
            }
        }
        return pos;
    }

    private static List<AnnotationView> readAnnotations(byte[] bytes, int length, int attrsPos, int[] offsets,
            int cpCount) {
        int attrCount = RawClassReader.u2(bytes, attrsPos);
        int ap = attrsPos + 2;
        List<AnnotationView> out = null;
        for (int i = 0; i < attrCount; i++) {
            int attrNameOff = offsets[RawClassReader.u2(bytes, ap)];
            int attrLen = RawClassReader.u4(bytes, ap + 2);
            int payload = ap + 6;
            if (attrNameOff != 0 && bytes[attrNameOff] == RawClassReader.TAG_UTF8) {
                int nameLen = RawClassReader.u2(bytes, attrNameOff + 1);
                boolean visible = nameLen == 25 && matchesAscii(bytes, attrNameOff + 3, "RuntimeVisibleAnnotations");
                boolean invisible = !visible
                        && nameLen == 27
                        && matchesAscii(bytes, attrNameOff + 3, "RuntimeInvisibleAnnotations");
                if (visible || invisible) {
                    if (out == null) {
                        out = new ArrayList<>();
                    }
                    int[] cursor = { payload + 2 };
                    int end = payload + attrLen;
                    int numAnns = RawClassReader.u2(bytes, payload);
                    for (int a = 0; a < numAnns && cursor[0] < end; a++) {
                        AnnotationView ann = readAnnotation(bytes, end, cursor, offsets, cpCount, visible);
                        if (ann != null) {
                            out.add(ann);
                        }
                    }
                }
            }
            ap = payload + attrLen;
        }
        return out == null ? List.of() : Collections.unmodifiableList(out);
    }

    private static boolean matchesAscii(byte[] bytes, int off, String text) {
        for (int i = 0, n = text.length(); i < n; i++) {
            if (bytes[off + i] != (byte) text.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable AnnotationView readAnnotation(byte[] bytes, int end, int[] cursor, int[] offsets,
            int cpCount, boolean visible) {
        if (cursor[0] + 4 > end) {
            return null;
        }
        int typeIdx = RawClassReader.u2(bytes, cursor[0]);
        int numPairs = RawClassReader.u2(bytes, cursor[0] + 2);
        cursor[0] += 4;
        String desc = RawClassReader.utf8At(bytes, offsets, cpCount, typeIdx);
        if (desc == null) {
            return null;
        }
        Map<String, Object> values = numPairs == 0 ? Map.of() : new Obj2ObjLinkedMap<String, Object>(numPairs).asMap();
        for (int p = 0; p < numPairs && cursor[0] + 2 <= end; p++) {
            int nameIdx = RawClassReader.u2(bytes, cursor[0]);
            cursor[0] += 2;
            String elemName = RawClassReader.utf8At(bytes, offsets, cpCount, nameIdx);
            if (elemName == null) {
                return null;
            }
            Object val = readElementValue(bytes, end, cursor, offsets, cpCount);
            if (val != null) {
                values.put(elemName, val);
            }
        }
        return new AnnotationView(desc, visible, values);
    }

    private static @Nullable Object readElementValue(byte[] bytes, int end, int[] cursor, int[] offsets, int cpCount) {
        if (cursor[0] >= end) {
            return null;
        }
        int tag = bytes[cursor[0]++] & 0xFF;
        return switch (tag) {
            case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z', 's' -> {
                if (cursor[0] + 2 > end) {
                    yield null;
                }
                int idx = RawClassReader.u2(bytes, cursor[0]);
                cursor[0] += 2;
                yield decodeConstElement(bytes, offsets, cpCount, tag, idx);
            }
            case 'e' -> {
                if (cursor[0] + 4 > end) {
                    yield null;
                }
                int typeIdx = RawClassReader.u2(bytes, cursor[0]);
                int nameIdx = RawClassReader.u2(bytes, cursor[0] + 2);
                cursor[0] += 4;
                yield RawClassReader.decodeUtf8(bytes, offsets[typeIdx]) + "." + RawClassReader.decodeUtf8(bytes,
                                offsets[nameIdx]);
            }
            case 'c' -> {
                if (cursor[0] + 2 > end) {
                    yield null;
                }
                int classInfoIdx = RawClassReader.u2(bytes, cursor[0]);
                cursor[0] += 2;
                yield Descriptor.type(RawClassReader.decodeUtf8(bytes, offsets[classInfoIdx]));
            }
            case '@' -> readAnnotation(bytes, end, cursor, offsets, cpCount, true);
            case '[' -> {
                if (cursor[0] + 2 > end) {
                    yield null;
                }
                int numValues = RawClassReader.u2(bytes, cursor[0]);
                cursor[0] += 2;
                List<Object> list = new ArrayList<>(numValues);
                for (int i = 0; i < numValues; i++) {
                    Object elem = readElementValue(bytes, end, cursor, offsets, cpCount);
                    if (elem != null) {
                        list.add(elem);
                    }
                }
                yield list;
            }
            default -> null;
        };
    }

    private static @Nullable Object decodeConstElement(byte[] bytes, int[] offsets, int cpCount, int tag, int idx) {
        if (idx <= 0 || idx >= cpCount || offsets[idx] == 0) {
            return null;
        }
        int off = offsets[idx];
        return switch (tag) {
            case 's' -> RawClassReader.decodeUtf8(bytes, off);
            case 'B' -> (byte) RawClassReader.u4(bytes, off + 1);
            case 'C' -> (char) RawClassReader.u4(bytes, off + 1);
            case 'I' -> RawClassReader.u4(bytes, off + 1);
            case 'S' -> (short) RawClassReader.u4(bytes, off + 1);
            case 'Z' -> RawClassReader.u4(bytes, off + 1) != 0;
            case 'F' -> Float.intBitsToFloat(RawClassReader.u4(bytes, off + 1));
            case 'J' -> RawClassReader.u8(bytes, off + 1);
            case 'D' -> Double.longBitsToDouble(RawClassReader.u8(bytes, off + 1));
            default -> null;
        };
    }

    public int majorVersion() {
        return majorVersion;
    }

    public int minorVersion() {
        return minorVersion;
    }

    public int flags() {
        return flags;
    }

    @Override
    public String name() {
        return name;
    }

    public String descriptor() {
        return Descriptor.type(name);
    }

    public @Nullable String superName() {
        return superName;
    }

    public @Nullable String superDescriptor() {
        return superName == null ? null : Descriptor.type(superName);
    }

    public List<String> interfaces() {
        return interfaces;
    }

    public boolean implementsInterface(String internalName) {
        return interfaces.contains(internalName);
    }

    public boolean isPublic() {
        return Access.isPublic(flags);
    }

    public boolean isInterface() {
        return Access.isInterface(flags);
    }

    public boolean isAbstract() {
        return Access.isAbstract(flags);
    }

    public boolean isFinal() {
        return Access.isFinal(flags);
    }

    public boolean isSynthetic() {
        return Access.isSynthetic(flags);
    }

    public ConstantPoolView constantPool() {
        ConstantPoolView p = pool;
        if (p == null) {
            pool = p = ConstantPoolView.of(bytes, length);
        }
        return p;
    }

    public List<FieldView> fields() {
        List<FieldView> f = fields;
        if (f == null) {
            fields = f = decodeFields();
        }
        return f;
    }

    public boolean hasField(String name) {
        return findField(name) != null;
    }

    public boolean hasField(String name, String descriptor) {
        return findField(name, descriptor) != null;
    }

    public @Nullable FieldView findField(String name, String descriptor) {
        for (FieldView f : fields()) {
            if (f.name().equals(name) && f.descriptor().equals(descriptor)) {
                return f;
            }
        }
        return null;
    }

    public @Nullable FieldView findField(String name) {
        for (FieldView f : fields()) {
            if (f.name().equals(name)) {
                return f;
            }
        }
        return null;
    }

    public List<FieldView> findFields(Predicate<FieldView> predicate) {
        List<FieldView> out = new ArrayList<>();
        for (FieldView f : fields()) {
            if (predicate.test(f)) {
                out.add(f);
            }
        }
        return out;
    }

    public List<MethodView> methods() {
        List<MethodView> m = methods;
        if (m == null) {
            methods = m = decodeMethods();
        }
        return m;
    }

    public boolean hasMethodNamed(String name) {
        for (MethodView m : methods()) {
            if (m.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasMethod(String name, String descriptor) {
        return findMethod(name, descriptor) != null;
    }

    public boolean hasConstructor(String descriptor) {
        return hasMethod(Descriptor.INIT, descriptor);
    }

    public boolean hasStaticInitializer() {
        return hasMethod(Descriptor.CLINIT, Descriptor.VOID_METHOD);
    }

    public @Nullable MethodView findMethod(String name, String descriptor) {
        for (MethodView m : methods()) {
            if (m.name().equals(name) && m.descriptor().equals(descriptor)) {
                return m;
            }
        }
        return null;
    }

    public List<MethodView> findMethods(Predicate<MethodView> predicate) {
        List<MethodView> out = new ArrayList<>();
        for (MethodView m : methods()) {
            if (predicate.test(m)) {
                out.add(m);
            }
        }
        return out;
    }

    public List<AnnotationView> annotations() {
        List<AnnotationView> a = annotations;
        if (a == null) {
            int[] offsets = RawClassReader.scratchFor(bytes, length);
            RawClassReader.indexPool(bytes, length, offsets);
            int cpCount = RawClassReader.u2(bytes, 8);
            annotations = a = readAnnotations(bytes, length, classAttrsOffset, offsets, cpCount);
        }
        return a;
    }

    public boolean hasAnnotation(String descriptor) {
        return MemberView.hasAnnotation(annotations(), descriptor);
    }

    private List<FieldView> decodeFields() {
        int[] offsets = RawClassReader.scratchFor(bytes, length);
        RawClassReader.indexPool(bytes, length, offsets);
        int cpCount = RawClassReader.u2(bytes, 8);
        int pos = fieldsOffset;
        int count = RawClassReader.u2(bytes, pos);
        pos += 2;
        if (count == 0) {
            return List.of();
        }
        List<FieldView> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int fieldFlags = RawClassReader.u2(bytes, pos);
            int nameOff = offsets[RawClassReader.u2(bytes, pos + 2)];
            int descOff = offsets[RawClassReader.u2(bytes, pos + 4)];
            int attrsPos = pos + 6;
            List<AnnotationView> anns = readAnnotations(bytes, length, attrsPos, offsets, cpCount);
            out.add(new FieldView(fieldFlags, RawClassReader.decodeUtf8(bytes, nameOff), RawClassReader.decodeUtf8(
                            bytes, descOff),
                    anns));
            pos = RawClassReader.skipAttributes(bytes, length, attrsPos);
        }
        return Collections.unmodifiableList(out);
    }

    private List<MethodView> decodeMethods() {
        int[] offsets = RawClassReader.scratchFor(bytes, length);
        RawClassReader.indexPool(bytes, length, offsets);
        int cpCount = RawClassReader.u2(bytes, 8);
        int pos = methodsOffset;
        int count = RawClassReader.u2(bytes, pos);
        pos += 2;
        if (count == 0) {
            return List.of();
        }
        List<MethodView> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int methodFlags = RawClassReader.u2(bytes, pos);
            int nameOff = offsets[RawClassReader.u2(bytes, pos + 2)];
            int descOff = offsets[RawClassReader.u2(bytes, pos + 4)];
            int attrsPos = pos + 6;
            int attrCount = RawClassReader.u2(bytes, attrsPos);
            int ap = attrsPos + 2;
            int codeStart = -1;
            int codeLength = 0;
            for (int j = 0; j < attrCount; j++) {
                int attrNameOff = offsets[RawClassReader.u2(bytes, ap)];
                int attrLen = RawClassReader.u4(bytes, ap + 2);
                int payload = ap + 6;
                if (attrNameOff != 0
                        && bytes[attrNameOff] == RawClassReader.TAG_UTF8
                        && RawClassReader.u2(bytes, attrNameOff + 1) == 4
                        && bytes[attrNameOff + 3] == 'C'
                        && bytes[attrNameOff + 4] == 'o'
                        && bytes[attrNameOff + 5] == 'd'
                        && bytes[attrNameOff + 6] == 'e') {
                    int attrCodeLen = RawClassReader.u4(bytes, payload + 4);
                    codeStart = payload + 8;
                    codeLength = attrCodeLen;
                }
                ap = payload + attrLen;
            }
            List<AnnotationView> anns = readAnnotations(bytes, length, attrsPos, offsets, cpCount);
            out.add(new MethodView(methodFlags, RawClassReader.decodeUtf8(bytes, nameOff), RawClassReader.decodeUtf8(
                            bytes, descOff),
                    anns, bytes, codeStart, codeLength));
            pos = ap;
        }
        return Collections.unmodifiableList(out);
    }

}
