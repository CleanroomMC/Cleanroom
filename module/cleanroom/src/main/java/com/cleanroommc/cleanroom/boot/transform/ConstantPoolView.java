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

import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.Named;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Zero-parse read-only view over a class file's constant pool.
 * Prefer {@link #matches(PoolFilter)} or the {@code forEach*} callbacks on hot paths to avoid allocating lists.
 */
public final class ConstantPoolView {

    private final byte[] bytes;
    private final int length;
    private final int entryCount;

    private ConstantPoolView(byte[] bytes, int length, int entryCount) {
        this.bytes = bytes;
        this.length = length;
        this.entryCount = entryCount;
    }

    public static ConstantPoolView of(byte[] classBytes) {
        return of(classBytes, classBytes.length);
    }

    public static ConstantPoolView of(byte[] classBytes, int length) {
        int count = length >= 10 && RawClassReader.u4(classBytes, 0) == RawClassReader.MAGIC
                ? RawClassReader.u2(classBytes, 8)
                : 0;
        return new ConstantPoolView(classBytes, length, count);
    }

    public int entryCount() {
        return entryCount;
    }

    public boolean matches(PoolFilter filter) {
        return filter.matches(bytes, length);
    }

    public boolean containsUtf8(String value) {
        return PoolFilter.containsUtf8(value).matches(bytes, length);
    }

    public boolean containsString(String literal) {
        return PoolFilter.containsStringLiteral(literal).matches(bytes, length);
    }

    public boolean containsClass(String internalName) {
        return PoolFilter.containsClass(internalName).matches(bytes, length);
    }

    public boolean containsMethodRef(String ownerInternalName, String name) {
        return PoolFilter.containsMethodRef(ownerInternalName, name).matches(bytes, length);
    }

    public boolean containsMethodRef(String ownerInternalName, String name, String descriptor) {
        return PoolFilter.containsMethodRef(ownerInternalName, name, descriptor).matches(bytes, length);
    }

    public boolean containsFieldRef(String ownerInternalName, String name) {
        return PoolFilter.containsFieldRef(ownerInternalName, name).matches(bytes, length);
    }

    public boolean containsFieldRef(String ownerInternalName, String name, String descriptor) {
        return PoolFilter.containsFieldRef(ownerInternalName, name, descriptor).matches(bytes, length);
    }

    public boolean containsSubstring(String substring) {
        return PoolFilter.containsSubstring(substring).matches(bytes, length);
    }

    /**
     * Visits every UTF-8 entry in the constant pool without decoding strings.
     */
    public void forEachUtf8(Utf8Consumer consumer) {
        int[] offsets = offsets();
        for (int i = 1; i < offsets.length; i++) {
            int off = offsets[i];
            if (off != 0 && bytes[off] == RawClassReader.TAG_UTF8) {
                consumer.accept(bytes, off + 3, RawClassReader.u2(bytes, off + 1));
            }
        }
    }

    public void forEachUtf8String(Consumer<String> consumer) {
        int[] offsets = offsets();
        for (int i = 1; i < offsets.length; i++) {
            int off = offsets[i];
            if (off != 0 && bytes[off] == RawClassReader.TAG_UTF8) {
                consumer.accept(RawClassReader.decodeUtf8(bytes, off));
            }
        }
    }

    public void forEachClass(Consumer<String> consumer) {
        int[] offsets = offsets();
        for (int i = 1; i < offsets.length; i++) {
            int off = offsets[i];
            if (off != 0 && bytes[off] == RawClassReader.TAG_CLASS) {
                String name = RawClassReader.readClassName(bytes, offsets, entryCount, i);
                if (name != null) {
                    consumer.accept(name);
                }
            }
        }
    }

    public void forEachString(Consumer<String> consumer) {
        int[] offsets = offsets();
        for (int i = 1; i < offsets.length; i++) {
            int off = offsets[i];
            if (off != 0 && bytes[off] == RawClassReader.TAG_STRING) {
                String value = RawClassReader.utf8At(bytes, offsets, entryCount, RawClassReader.u2(bytes, off + 1));
                if (value != null) {
                    consumer.accept(value);
                }
            }
        }
    }

    public void forEachMethodRef(Consumer<MemberRef> consumer) {
        forEachMemberRef(true, consumer);
    }

    public void forEachFieldRef(Consumer<MemberRef> consumer) {
        forEachMemberRef(false, consumer);
    }

    public List<String> utf8s() {
        List<String> out = new ArrayList<>();
        forEachUtf8String(out::add);
        return out;
    }

    public List<String> classNames() {
        List<String> out = new ArrayList<>();
        forEachClass(out::add);
        return out;
    }

    public List<String> stringLiterals() {
        List<String> out = new ArrayList<>();
        forEachString(out::add);
        return out;
    }

    public List<MemberRef> methodRefs() {
        List<MemberRef> out = new ArrayList<>();
        forEachMethodRef(out::add);
        return out;
    }

    public List<MemberRef> fieldRefs() {
        List<MemberRef> out = new ArrayList<>();
        forEachFieldRef(out::add);
        return out;
    }

    private void forEachMemberRef(boolean methods, Consumer<MemberRef> consumer) {
        int[] offsets = offsets();
        for (int i = 1; i < offsets.length; i++) {
            int off = offsets[i];
            if (off == 0) {
                continue;
            }
            int tag = bytes[off];
            boolean match = methods
                    ? (tag == RawClassReader.TAG_METHODREF || tag == RawClassReader.TAG_INTERFACE_METHODREF)
                    : tag == RawClassReader.TAG_FIELDREF;
            if (!match) {
                continue;
            }
            int clsIdx = RawClassReader.u2(bytes, off + 1);
            int natIdx = RawClassReader.u2(bytes, off + 3);
            String owner = RawClassReader.readClassName(bytes, offsets, entryCount, clsIdx);
            if (owner == null || natIdx <= 0 || natIdx >= entryCount) {
                continue;
            }
            int natOff = offsets[natIdx];
            if (natOff == 0 || bytes[natOff] != RawClassReader.TAG_NAME_AND_TYPE) {
                continue;
            }
            String name = RawClassReader.utf8At(bytes, offsets, entryCount, RawClassReader.u2(bytes, natOff + 1));
            String descriptor = RawClassReader.utf8At(bytes, offsets, entryCount, RawClassReader.u2(bytes, natOff + 3));
            if (name != null && descriptor != null) {
                consumer.accept(new MemberRef(owner, name, descriptor, tag == RawClassReader.TAG_INTERFACE_METHODREF));
            }
        }
    }

    /**
     * Returns a copy of the pool offsets, empty if the pool is malformed. A visitor may index another class, which
     * overwrites the shared table.
     */
    private int[] offsets() {
        int[] shared = RawClassReader.scratchFor(bytes, length);
        return RawClassReader.indexPool(bytes, length, shared) < 0 ? new int[0] : Arrays.copyOf(shared, entryCount);
    }

    /**
     * Zero-allocation callback receiving raw UTF-8 constant-pool bytes.
     */
    @FunctionalInterface
    public interface Utf8Consumer {

        void accept(byte[] bytes, int offset, int length);

    }

    public record MemberRef(String owner, String name, String descriptor, boolean isInterface) implements Named { }

}
