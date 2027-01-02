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

import com.cleanroommc.cleanroom.boot.transform.internal.InsnCursor;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

/**
 * Lazy bytecode inspection and search helper over a single method body, backed directly by raw class bytes.
 */
public final class CodeSearch implements Iterable<InstructionView> {

    private static final CodeSearch EMPTY = new CodeSearch(new byte[0], -1, 0);

    private final byte[] bytes;
    private final int codeStart;
    private final int codeLength;

    private CodeSearch(byte[] bytes, int codeStart, int codeLength) {
        this.bytes = bytes;
        this.codeStart = codeStart;
        this.codeLength = codeLength;
    }

    static CodeSearch of(byte[] bytes, int codeStart, int codeLength) {
        return codeStart < 0 ? EMPTY : new CodeSearch(bytes, codeStart, codeLength);
    }

    public boolean isEmpty() {
        return codeStart < 0 || codeLength == 0;
    }

    public boolean contains(InstructionMatch match) {
        return findFirst(match) != null;
    }

    public int count(InstructionMatch match) {
        if (isEmpty()) {
            return 0;
        }
        Cursor cursor = new Cursor(bytes, codeStart, codeLength);
        int hits = 0;
        while (cursor.next()) {
            if (match.test(cursor)) {
                hits++;
            }
        }
        return hits;
    }

    public @Nullable InstructionView findFirst(InstructionMatch match) {
        if (isEmpty()) {
            return null;
        }
        Cursor cursor = new Cursor(bytes, codeStart, codeLength);
        while (cursor.next()) {
            if (match.test(cursor)) {
                return cursor.snapshot();
            }
        }
        return null;
    }

    public List<InstructionView> findAll(InstructionMatch match) {
        if (isEmpty()) {
            return List.of();
        }
        List<InstructionView> out = new ArrayList<>();
        Cursor cursor = new Cursor(bytes, codeStart, codeLength);
        while (cursor.next()) {
            if (match.test(cursor)) {
                out.add(cursor.snapshot());
            }
        }
        return out;
    }

    public List<InstructionView> instructions() {
        return findAll(InstructionMatch.any());
    }

    @Override
    public Iterator<InstructionView> iterator() {
        return instructions().iterator();
    }

    public boolean referencesMethod(String ownerInternalName, String name, @Nullable String descriptor) {
        return contains(InstructionMatch.call(null, ownerInternalName, name, descriptor, null));
    }

    public boolean referencesField(String ownerInternalName, String name, @Nullable String descriptor) {
        return contains(new InstructionMatch.MemberMatch(true, null, null, Descriptor.internalName(ownerInternalName),
                name, descriptor));
    }

    public boolean referencesClass(String internalName) {
        String internal = Descriptor.internalName(internalName);
        return contains(InstructionMatch.allocation(internal)
                        .or(InstructionMatch.checkCast(internal))
                        .or(InstructionMatch.instanceOf(internal))
                        .or(InstructionMatch.classConstant(internal)));
    }

    public boolean containsString(String literal) {
        return contains(InstructionMatch.stringConstant(literal));
    }

    /**
     * Finds the first contiguous instruction sequence matching {@code pattern} and returns its starting index
     * in {@link #instructions()}, or {@code -1} if absent.
     */
    public int findSequence(InstructionMatch... pattern) {
        if (pattern.length == 0 || isEmpty()) {
            return -1;
        }
        List<InstructionView> insns = instructions();
        int n = insns.size();
        int p = pattern.length;
        outer:
        for (int i = 0; i <= n - p; i++) {
            for (int j = 0; j < p; j++) {
                if (!pattern[j].test(insns.get(i + j))) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /**
     * Extracts instructions from the first instruction matching {@code start} (inclusive) through the first
     * subsequent instruction matching {@code end} (inclusive), or {@link CodeSlice#empty()} if either is absent.
     */
    public CodeSlice slice(InstructionMatch start, InstructionMatch end) {
        if (isEmpty()) {
            return CodeSlice.empty();
        }
        List<InstructionView> captured = null;
        Cursor cursor = new Cursor(bytes, codeStart, codeLength);
        while (cursor.next()) {
            if (captured == null) {
                if (start.test(cursor)) {
                    captured = new ArrayList<>();
                    captured.add(cursor.snapshot());
                    if (end.test(cursor)) {
                        return new CodeSlice(List.copyOf(captured));
                    }
                }
            } else {
                captured.add(cursor.snapshot());
                if (end.test(cursor)) {
                    return new CodeSlice(List.copyOf(captured));
                }
            }
        }
        return CodeSlice.empty();
    }

    /**
     * Walks the instructions of a Code attribute. One cursor is reused for all of them, so callers must not keep it.
     */
    private static final class Cursor extends InsnCursor {

        private final byte[] bytes;
        private final int codeStart;
        private final int codeLength;
        private final int[] cpOffsets;
        private final int cpCount;

        private int nextPc;
        private int pc;
        private boolean wide;

        Cursor(byte[] bytes, int codeStart, int codeLength) {
            this.bytes = bytes;
            this.codeStart = codeStart;
            this.codeLength = codeLength;
            int[] shared = RawClassReader.scratchFor(bytes, bytes.length);
            int after = RawClassReader.indexPool(bytes, bytes.length, shared);
            this.cpCount = after >= 0 ? RawClassReader.u2(bytes, 8) : 0;
            // A predicate may index another class, which overwrites the shared table
            this.cpOffsets = Arrays.copyOf(shared, cpCount);
        }

        boolean next() {
            if (cpCount == 0 || nextPc >= codeLength) {
                return false;
            }
            int len = RawClassReader.instructionLength(bytes, codeStart, codeLength, nextPc);
            if (len <= 0) {
                return false;
            }
            pc = nextPc;
            nextPc += len;
            clear();
            wide = false;

            int at = codeStart + pc;
            int rawOp = bytes[at] & 0xFF;
            // WIDE doubles the operand size of the instruction it prefixes
            if (rawOp == 196) { // WIDE
                wide = true;
                rawOp = bytes[at + 1] & 0xFF;
                at++;
            }
            Op resolved = Op.fromBytecode(rawOp);
            if (resolved == null) {
                return false;
            }
            this.op = resolved;
            decode(at, rawOp);
            return true;
        }

        private void decode(int at, int rawOp) {
            switch (rawOp) {
                case 2, 3, 4, 5, 6, 7, 8 -> {
                    int v = rawOp - 3; // ICONST_M1(2)->-1 .. ICONST_5(8)->5
                    intValue = v;
                    constantValue = v;
                }
                // LCONST, FCONST and DCONST
                case 9, 10 -> constantValue = (long) (rawOp - 9);
                case 11, 12, 13 -> constantValue = (float) (rawOp - 11);
                case 14, 15 -> constantValue = (double) (rawOp - 14);
                // BIPUSH
                case 16 -> {
                    int v = bytes[at + 1];
                    intValue = v;
                    constantValue = v;
                }
                // SIPUSH
                case 17 -> {
                    int v = RawClassReader.s2(bytes, at + 1);
                    intValue = v;
                    constantValue = v;
                }
                // LDC, then LDC_W and LDC2_W
                case 18 -> decodeConstant(bytes[at + 1] & 0xFF);
                case 19, 20 -> decodeConstant(RawClassReader.u2(bytes, at + 1));
                // ILOAD to ALOAD, ISTORE to ASTORE and RET
                case 21, 22, 23, 24, 25, 54, 55, 56, 57, 58, 169 ->
                        varSlot = wide ? RawClassReader.u2(bytes, at + 1) : (bytes[at + 1] & 0xFF);
                // ILOAD_0 to ALOAD_3, four opcodes per type with the slot in the opcode
                case 26, 27, 28, 29 -> varSlot = rawOp - 26;
                case 30, 31, 32, 33 -> varSlot = rawOp - 30;
                case 34, 35, 36, 37 -> varSlot = rawOp - 34;
                case 38, 39, 40, 41 -> varSlot = rawOp - 38;
                case 42, 43, 44, 45 -> varSlot = rawOp - 42;
                // ISTORE_0 to ASTORE_3, laid out the same way
                case 59, 60, 61, 62 -> varSlot = rawOp - 59;
                case 63, 64, 65, 66 -> varSlot = rawOp - 63;
                case 67, 68, 69, 70 -> varSlot = rawOp - 67;
                case 71, 72, 73, 74 -> varSlot = rawOp - 71;
                case 75, 76, 77, 78 -> varSlot = rawOp - 75;
                case 132 -> { // IINC
                    if (wide) {
                        varSlot = RawClassReader.u2(bytes, at + 1);
                        increment = RawClassReader.s2(bytes, at + 3);
                    } else {
                        varSlot = bytes[at + 1] & 0xFF;
                        increment = bytes[at + 2];
                    }
                }
                // GETSTATIC to INVOKEINTERFACE
                case 178, 179, 180, 181, 182, 183, 184, 185 -> decodeMemberRef(RawClassReader.u2(bytes, at + 1));
                case 197 -> { // MULTIANEWARRAY
                    typeName = RawClassReader.readClassName(bytes, cpOffsets, cpCount, RawClassReader.u2(bytes,
                                    at + 1));
                    intValue = bytes[at + 3] & 0xFF;
                }
                // NEW, ANEWARRAY, CHECKCAST and INSTANCEOF
                case 187, 189, 192, 193 ->
                        typeName = RawClassReader.readClassName(bytes, cpOffsets, cpCount, RawClassReader.u2(bytes,
                                        at + 1));
                case 188 -> intValue = bytes[at + 1] & 0xFF; // NEWARRAY atype
                default -> { }
            }
        }

        private void decodeConstant(int index) {
            if (index <= 0 || index >= cpCount) {
                return;
            }
            int off = cpOffsets[index];
            if (off == 0) {
                return;
            }
            switch (bytes[off]) {
                case RawClassReader.TAG_INTEGER -> {
                    int v = RawClassReader.u4(bytes, off + 1);
                    intValue = v;
                    constantValue = v;
                }
                case RawClassReader.TAG_FLOAT ->
                        constantValue = Float.intBitsToFloat(RawClassReader.u4(bytes, off + 1));
                case RawClassReader.TAG_LONG -> constantValue = RawClassReader.u8(bytes, off + 1);
                case RawClassReader.TAG_DOUBLE ->
                        constantValue = Double.longBitsToDouble(RawClassReader.u8(bytes, off + 1));
                case RawClassReader.TAG_STRING -> constantValue = utf8At(RawClassReader.u2(bytes, off + 1));
                case RawClassReader.TAG_CLASS -> {
                    String name = RawClassReader.readClassName(bytes, cpOffsets, cpCount, index);
                    if (name != null) {
                        constantValue = new Descriptor.ClassConstant(name);
                    }
                }
                case RawClassReader.TAG_METHOD_TYPE -> {
                    String descriptor = utf8At(RawClassReader.u2(bytes, off + 1));
                    if (descriptor != null) {
                        constantValue = new Descriptor.MethodTypeConstant(descriptor);
                    }
                }
                default -> { }
            }
        }

        private void decodeMemberRef(int index) {
            if (index <= 0 || index >= cpCount) {
                return;
            }
            int off = cpOffsets[index];
            if (off == 0) {
                return;
            }
            isInterfaceCall = bytes[off] == RawClassReader.TAG_INTERFACE_METHODREF;
            int clsIdx = RawClassReader.u2(bytes, off + 1);
            int natIdx = RawClassReader.u2(bytes, off + 3);
            owner = RawClassReader.readClassName(bytes, cpOffsets, cpCount, clsIdx);
            if (natIdx > 0 && natIdx < cpCount) {
                int natOff = cpOffsets[natIdx];
                if (natOff != 0 && bytes[natOff] == RawClassReader.TAG_NAME_AND_TYPE) {
                    memberName = utf8At(RawClassReader.u2(bytes, natOff + 1));
                    memberDescriptor = utf8At(RawClassReader.u2(bytes, natOff + 3));
                }
            }
        }

        private @Nullable String utf8At(int index) {
            return RawClassReader.utf8At(bytes, cpOffsets, cpCount, index);
        }

    }

}
