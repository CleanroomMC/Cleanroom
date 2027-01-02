/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform.internal;

import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AfterRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.FieldRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SequenceActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SequenceRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteAction;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteRule;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.vectra.internal.SharedArrays;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Applies supported edits to a copy of the class bytes without building a class model.
 * <p>
 * Supports access flag changes, opcode swaps of the same width, branch inversions, {@code BIPUSH}, {@code SIPUSH} and
 * {@code ICONST_*} swaps, adjacent pairs of the same width, and string literals that nothing else in the class shares.
 * <p>
 * Returns the input array itself when nothing changes, and {@link #FALLBACK} when the plan needs another backend.
 */
public final class SurgicalPatcher {

    /**
     * Returned when the patcher cannot apply the plan.
     */
    public static final byte[] FALLBACK = SharedArrays.BYTES_0;

    private static final byte[] CODE_ATTR = "Code".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CONSTANT_VALUE_ATTR = "ConstantValue".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SOURCE_FILE_ATTR = "SourceFile".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] STACK_MAP_TABLE_ATTR = "StackMapTable".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LINE_NUMBER_TABLE_ATTR = "LineNumberTable".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DEPRECATED_ATTR = "Deprecated".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SYNTHETIC_ATTR = "Synthetic".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] EXCEPTIONS_ATTR = "Exceptions".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NEST_HOST_ATTR = "NestHost".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] NEST_MEMBERS_ATTR = "NestMembers".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PERMITTED_SUBCLASSES_ATTR = "PermittedSubclasses".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SOURCE_DEBUG_EXT_ATTR = "SourceDebugExtension".getBytes(StandardCharsets.US_ASCII);

    private SurgicalPatcher() { }

    /**
     * Attempts to apply {@code plan} directly to {@code input}. Never mutates {@code input}.
     *
     * @return {@code input} itself if nothing changed, a patched copy if changed, or {@link #FALLBACK} to decline
     */
    public static byte[] tryApply(CompiledPlan plan, byte[] input) {
        if (plan.isEmpty()) {
            return input;
        }
        int length = input.length;
        int[] shared = RawClassReader.scratchFor(input, length);
        int pos = RawClassReader.indexPool(input, length, shared);
        if (pos < 0 || pos + 8 > length) {
            return FALLBACK;
        }
        int cpCount = RawClassReader.u2(input, 8);
        // A selector predicate may index another class, which overwrites the shared table
        int[] offsets = Arrays.copyOf(shared, cpCount);
        byte[] out = null;

        // 1. Class access flags
        if (plan.classFlagsAdd != 0 || plan.classFlagsRemove != 0) {
            int cur = RawClassReader.u2(input, pos);
            int next = (cur & ~plan.classFlagsRemove) | plan.classFlagsAdd;
            if (next != cur) {
                out = input.clone();
                RawClassReader.putU2(out, pos, next);
            }
        }

        int ifaceCount = RawClassReader.u2(input, pos + 6);
        int fieldsPos = pos + 8 + ifaceCount * 2;
        if (fieldsPos + 2 > length) {
            return FALLBACK;
        }

        // 2. Fields (access flag toggles only)
        int fieldCount = RawClassReader.u2(input, fieldsPos);
        int curPos = fieldsPos + 2;
        List<FieldRule> fieldRules = plan.fieldRules;
        for (int i = 0; i < fieldCount; i++) {
            if (curPos + 8 > length) {
                return FALLBACK;
            }
            if (!fieldRules.isEmpty()) {
                int fieldFlags = RawClassReader.u2(input, curPos);
                int nameOff = offsets[RawClassReader.u2(input, curPos + 2)];
                int descOff = offsets[RawClassReader.u2(input, curPos + 4)];
                if (nameOff == 0 || descOff == 0) {
                    return FALLBACK;
                }
                String fieldName = null;
                String fieldDesc = null;
                int nextFlags = fieldFlags;
                for (FieldRule fr : fieldRules) {
                    String reqName = fr.selector().exactName();
                    if (reqName != null) {
                        if (fieldName == null) {
                            fieldName = RawClassReader.decodeUtf8(input, nameOff);
                        }
                        if (!reqName.equals(fieldName)) {
                            continue;
                        }
                    }
                    String reqDesc = fr.selector().exactDescriptor();
                    if (reqDesc != null) {
                        if (fieldDesc == null) {
                            fieldDesc = RawClassReader.decodeUtf8(input, descOff);
                        }
                        if (!reqDesc.equals(fieldDesc)) {
                            continue;
                        }
                    }
                    nextFlags = (nextFlags & ~fr.flagsRemove()) | fr.flagsAdd();
                }
                if (nextFlags != fieldFlags) {
                    if (out == null) {
                        out = input.clone();
                    }
                    RawClassReader.putU2(out, curPos, nextFlags);
                }
            }
            curPos = RawClassReader.skipAttributes(input, length, curPos + 6);
            if (curPos < 0) {
                return FALLBACK;
            }
        }

        // 3. Methods (access flags + same-width bytecode + safe string literal swaps)
        if (curPos + 2 > length) {
            return FALLBACK;
        }
        int methodCount = RawClassReader.u2(input, curPos);
        curPos += 2;
        List<MethodRule> methodRules = plan.methodRules;
        if (!methodRules.isEmpty()) {
            // Check whether any rule wants a string literal swap (needs CP analysis only if present)
            boolean hasStringSwap = hasStringSwap(methodRules);
            // A string swap changes the length of the class, so it only runs alone
            if (hasStringSwap
                    && (out != null
                            || plan.classFlagsAdd != 0
                            || plan.classFlagsRemove != 0
                            || !plan.fieldRules.isEmpty()
                            || plan.methodRules.size() > 1
                            || hasNonStringRule(methodRules))) {
                return FALLBACK;
            }
            if (hasStringSwap) {
                return tryStringSwap(input, length, offsets, cpCount, pos, curPos, methodCount, methodRules.getFirst());
            }
            for (int i = 0; i < methodCount; i++) {
                if (curPos + 8 > length) {
                    return FALLBACK;
                }
                int methodFlags = RawClassReader.u2(input, curPos);
                int nameOff = offsets[RawClassReader.u2(input, curPos + 2)];
                int descOff = offsets[RawClassReader.u2(input, curPos + 4)];
                if (nameOff == 0 || descOff == 0) {
                    return FALLBACK;
                }
                String methodName = null;
                String methodDesc = null;
                int attrsPos = curPos + 6;
                int attrCount = RawClassReader.u2(input, attrsPos);
                int nextFlags = methodFlags;
                boolean matchedAnyBodyRule = false;
                for (MethodRule mr : methodRules) {
                    if (!mr.selector().allMethods()) {
                        if (methodName == null) {
                            methodName = RawClassReader.decodeUtf8(input, nameOff);
                            methodDesc = RawClassReader.decodeUtf8(input, descOff);
                        }
                        if (!mr.selector().matches(methodName, methodDesc, methodFlags)) {
                            continue;
                        }
                    }
                    nextFlags = (nextFlags & ~mr.flagsRemove()) | mr.flagsAdd();
                    if (!mr.siteRules().isEmpty() || !mr.afterRules().isEmpty() || !mr.sequenceRules().isEmpty()) {
                        matchedAnyBodyRule = true;
                    }
                }
                if (nextFlags != methodFlags) {
                    if (out == null) {
                        out = input.clone();
                    }
                    RawClassReader.putU2(out, curPos, nextFlags);
                }
                int ap = attrsPos + 2;
                for (int j = 0; j < attrCount; j++) {
                    if (ap + 6 > length) {
                        return FALLBACK;
                    }
                    int attrNameOff = offsets[RawClassReader.u2(input, ap)];
                    int attrLen = RawClassReader.u4(input, ap + 2);
                    int payload = ap + 6;
                    if (attrLen < 0 || payload + attrLen > length) {
                        return FALLBACK;
                    }
                    if (matchedAnyBodyRule
                            && attrNameOff != 0
                            && RawClassReader.utf8Equals(input, attrNameOff, CODE_ATTR)) {
                        if (payload + 8 > length) {
                            return FALLBACK;
                        }
                        int codeLen = RawClassReader.u4(input, payload + 4);
                        int codeStart = payload + 8;
                        if (codeLen < 0 || codeStart + codeLen > payload + attrLen) {
                            return FALLBACK;
                        }
                        if (methodName == null) {
                            methodName = RawClassReader.decodeUtf8(input, nameOff);
                            methodDesc = RawClassReader.decodeUtf8(input, descOff);
                        }
                        // The first edit copies the input and later ones reuse the copy
                        byte[] working = out != null ? out : input;
                        byte[] patched = patchCode(input, working, codeStart, codeLen, offsets, cpCount, methodName,
                                methodDesc, methodFlags, methodRules);
                        if (patched == FALLBACK) {
                            return FALLBACK;
                        }
                        out = patched == input ? out : patched;
                    }
                    ap = payload + attrLen;
                }
                curPos = ap;
            }
        }
        return out == null ? input : out;
    }

    private static byte[] patchCode(byte[] original, byte[] working, int codeStart, int codeLen, int[] offsets,
            int cpCount, String methodName, String methodDesc, int methodFlags, List<MethodRule> methodRules) {
        // Every edit keeps its instruction's width, so offsets into the original hold for the copy
        for (MethodRule mr : methodRules) {
            if (!mr.selector().allMethods() && !mr.selector().matches(methodName, methodDesc, methodFlags)) {
                continue;
            }
            // Site rules
            List<SiteRule> sites = mr.siteRules();
            int siteTotal = sites.size();
            if (siteTotal > 0) {
                int[] ruleCount = new int[siteTotal];
                int pc = 0;
                while (pc < codeLen) {
                    int insnLen = RawClassReader.instructionLength(original, codeStart, codeLen, pc);
                    if (insnLen <= 0) {
                        return FALLBACK;
                    }
                    int rawOp = working[codeStart + pc] & 0xFF;
                    for (int r = 0; r < siteTotal; r++) {
                        SiteRule sr = sites.get(r);
                        Op target = InstructionMatch.exactOpcodeOrNull(sr.match());
                        if (target == null || target.bytecode() != rawOp) {
                            continue;
                        }
                        int hitIdx = ruleCount[r]++;
                        if (sr.ordinal() >= 0 && hitIdx != sr.ordinal()) {
                            continue;
                        }
                        if (sr.once() && hitIdx > (Math.max(sr.ordinal(), 0))) {
                            continue;
                        }
                        if (working == original) {
                            working = original.clone();
                        }
                        if (!applySameWidthSite(working, codeStart + pc, rawOp, insnLen, sr.action())) {
                            return FALLBACK;
                        }
                        rawOp = working[codeStart + pc] & 0xFF;
                    }
                    pc += insnLen;
                }
            }
            // After rules (anchor => immediate next instruction)
            for (AfterRule ar : mr.afterRules()) {
                boolean armed = false;
                boolean fired = false;
                int hits = 0;
                Op anchorOp = InstructionMatch.exactOpcodeOrNull(ar.anchor());
                String anchorStr = InstructionMatch.exactStringConstantOrNull(ar.anchor());
                byte[] anchorStrBytes = anchorStr != null ? RawClassReader.encodeModifiedUtf8(anchorStr) : null;
                Integer anchorInt = InstructionMatch.exactIntConstantOrNull(ar.anchor());
                Op targetOp = InstructionMatch.exactOpcodeOrNull(ar.target());
                if (targetOp == null) {
                    return FALLBACK;
                }
                int pc = 0;
                while (pc < codeLen) {
                    int insnLen = RawClassReader.instructionLength(original, codeStart, codeLen, pc);
                    if (insnLen <= 0) {
                        return FALLBACK;
                    }
                    int origOp = original[codeStart + pc] & 0xFF;
                    if (armed && !fired && origOp == targetOp.bytecode()) {
                        int idx = hits++;
                        if (ar.ordinal() < 0 || idx == ar.ordinal()) {
                            if (working == original) {
                                working = original.clone();
                            }
                            if (!applySameWidthSite(working, codeStart + pc, origOp, insnLen, ar.action())) {
                                return FALLBACK;
                            }
                            if (ar.once()) {
                                fired = true;
                            }
                        }
                    }
                    // The rule only looks at the instruction right after its anchor
                    armed = matchesAnchor(original, codeStart + pc, origOp, offsets, cpCount, anchorOp, anchorStrBytes,
                            anchorInt);
                    pc += insnLen;
                }
            }
            // Sequence rules (exact opcode pairs)
            for (SequenceRule sq : mr.sequenceRules()) {
                Op firstOp = InstructionMatch.exactOpcodeOrNull(sq.first());
                Op secondOp = InstructionMatch.exactOpcodeOrNull(sq.second());
                if (firstOp == null || secondOp == null || sq.op() == null) {
                    return FALLBACK;
                }
                int prevPc = -1;
                int prevOp = -1;
                int prevLen = 0;
                boolean fired = false;
                int pc = 0;
                while (pc < codeLen) {
                    int insnLen = RawClassReader.instructionLength(original, codeStart, codeLen, pc);
                    if (insnLen <= 0) {
                        return FALLBACK;
                    }
                    int rawOp = working[codeStart + pc] & 0xFF;
                    if (!fired && prevOp == firstOp.bytecode() && rawOp == secondOp.bytecode()) {
                        if (sq.kind() == SequenceActionKind.REPLACE_FIRST_OP) {
                            if (prevLen != 1 || sq.op().size() != 1) {
                                return FALLBACK;
                            }
                            if (working == original) {
                                working = original.clone();
                            }
                            working[codeStart + prevPc] = (byte) sq.op().bytecode();
                        } else if (sq.kind() == SequenceActionKind.REPLACE_SECOND_OP) {
                            if (insnLen != 1 || sq.op().size() != 1) {
                                return FALLBACK;
                            }
                            if (working == original) {
                                working = original.clone();
                            }
                            working[codeStart + pc] = (byte) sq.op().bytecode();
                        } else {
                            return FALLBACK;
                        }
                        if (sq.once()) {
                            fired = true;
                        }
                        // A matched pair can't start the next one
                        rawOp = -1;
                    }
                    prevPc = pc;
                    prevOp = rawOp;
                    prevLen = insnLen;
                    pc += insnLen;
                }
            }
        }
        return working;
    }

    private static boolean matchesAnchor(byte[] bytes, int at, int rawOp, int[] offsets, int cpCount, Op anchorOp,
            byte[] anchorStrBytes, Integer anchorInt) {
        if (anchorOp != null) {
            return rawOp == anchorOp.bytecode();
        }
        if (anchorStrBytes != null) {
            int cpIdx = -1;
            if (rawOp == 18) { // LDC
                cpIdx = bytes[at + 1] & 0xFF;
            } else if (rawOp == 19) { // LDC_W
                cpIdx = RawClassReader.u2(bytes, at + 1);
            } else {
                return false;
            }
            if (cpIdx <= 0 || cpIdx >= cpCount) {
                return false;
            }
            int strOff = offsets[cpIdx];
            if (strOff == 0 || bytes[strOff] != RawClassReader.TAG_STRING) {
                return false;
            }
            int utfIdx = RawClassReader.u2(bytes, strOff + 1);
            if (utfIdx <= 0 || utfIdx >= cpCount || offsets[utfIdx] == 0) {
                return false;
            }
            return RawClassReader.utf8Equals(bytes, offsets[utfIdx], anchorStrBytes);
        }
        if (anchorInt != null) {
            int target = anchorInt;
            // ICONST_M1 to ICONST_5 hold the value in the opcode
            if (rawOp >= 2 && rawOp <= 8) {
                return (rawOp - 3) == target;
            }
            // BIPUSH
            if (rawOp == 16) {
                return bytes[at + 1] == target;
            }
            // SIPUSH
            if (rawOp == 17) {
                return RawClassReader.s2(bytes, at + 1) == target;
            }
            // LDC and LDC_W
            if (rawOp == 18 || rawOp == 19) {
                int cpIdx = rawOp == 18 ? (bytes[at + 1] & 0xFF) : RawClassReader.u2(bytes, at + 1);
                if (cpIdx > 0
                        && cpIdx < cpCount
                        && offsets[cpIdx] != 0
                        && bytes[offsets[cpIdx]] == RawClassReader.TAG_INTEGER) {
                    return RawClassReader.u4(bytes, offsets[cpIdx] + 1) == target;
                }
            }
        }
        return false;
    }

    private static boolean applySameWidthSite(byte[] out, int at, int rawOp, int insnLen, SiteAction action) {
        return switch (action.kind()) {
            case INVERT_BRANCH -> {
                Op op = Op.fromBytecode(rawOp);
                Op inv = op == null ? null : op.invertBranch();
                if (inv == null || insnLen != 3) {
                    yield false;
                }
                out[at] = (byte) inv.bytecode();
                yield true;
            }
            case NOP -> {
                if (insnLen != 1) {
                    yield false;
                }
                out[at] = 0;
                yield true;
            }
            case REPLACE_OP -> {
                Op repl = action.op();
                if (repl == null || repl.size() != insnLen) {
                    yield false;
                }
                Op orig = Op.fromBytecode(rawOp);
                if (insnLen == 1) {
                    if (repl.isBranch()) {
                        yield false;
                    }
                } else if (insnLen == 3) {
                    if (orig == null || !orig.isConditionalBranch() || !repl.isConditionalBranch()) {
                        yield false;
                    }
                } else {
                    yield false;
                }
                out[at] = (byte) repl.bytecode();
                yield true;
            }
            case REPLACE_INT -> {
                // BIPUSH, SIPUSH and ICONST_* can only take a value of the same width
                int v = action.intValue();
                if (rawOp == 16 && v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) {
                    out[at + 1] = (byte) v;
                    yield true;
                }
                if (rawOp == 17 && v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) {
                    RawClassReader.putU2(out, at + 1, v & 0xFFFF);
                    yield true;
                }
                if (rawOp >= 2 && rawOp <= 8 && v >= -1 && v <= 5) {
                    out[at] = (byte) (3 + v);
                    yield true;
                }
                yield false;
            }
            default -> false;
        };
    }

    private static boolean hasStringSwap(List<MethodRule> methodRules) {
        for (MethodRule mr : methodRules) {
            for (SiteRule sr : mr.siteRules()) {
                if (sr.action().kind() == SiteActionKind.REPLACE_CONST) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasNonStringRule(List<MethodRule> methodRules) {
        for (MethodRule mr : methodRules) {
            if (mr.flagsAdd() != 0
                    || mr.flagsRemove() != 0
                    || !mr.afterRules().isEmpty()
                    || !mr.sequenceRules().isEmpty()) {
                return true;
            }
            for (SiteRule sr : mr.siteRules()) {
                if (sr.action().kind() != SiteActionKind.REPLACE_CONST) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Replaces a string literal in every method. Returns {@link #FALLBACK} when anything besides the matching
     * {@code CONSTANT_String} entry uses its UTF-8 entry, such as an annotation, a field or a descriptor.
     */
    private static byte[] tryStringSwap(byte[] input, int length, int[] offsets, int cpCount, int pos, int methodsPos,
            int methodCount, MethodRule rule) {
        if (!rule.selector().allMethods() || rule.siteRules().size() != 1) {
            return FALLBACK;
        }
        SiteRule sr = rule.siteRules().getFirst();
        if (sr.ordinal() >= 0 || sr.once() || sr.expectCount() >= 0) {
            return FALLBACK;
        }
        String oldStr = InstructionMatch.exactStringConstantOrNull(sr.match());
        if (oldStr == null || !(sr.action().constant() instanceof String newStr)) {
            return FALLBACK;
        }
        if (oldStr.equals(newStr)) {
            return input;
        }
        byte[] oldBytes = RawClassReader.encodeModifiedUtf8(oldStr);
        int stringEntry = -1;
        int utfEntry = -1;
        for (int i = 1; i < cpCount; i++) {
            int off = offsets[i];
            if (off != 0 && input[off] == RawClassReader.TAG_STRING) {
                int utfIdx = RawClassReader.u2(input, off + 1);
                if (utfIdx > 0
                        && utfIdx < cpCount
                        && offsets[utfIdx] != 0
                        && RawClassReader.utf8Equals(input, offsets[utfIdx], oldBytes)) {
                    if (stringEntry != -1) {
                        // Two String entries hold this text, so leave it to ASM
                        return FALLBACK;
                    }
                    stringEntry = i;
                    utfEntry = utfIdx;
                }
            }
        }
        if (stringEntry == -1) {
            return input;
        }
        // Verify utfEntry is ONLY referenced by stringEntry (never by annotations, ConstantValue, etc.)
        if (isUtfReferencedElsewhere(input, length, offsets, cpCount, pos, utfEntry, stringEntry)) {
            return FALLBACK;
        }
        // Nothing loads the string, nothing to change
        if (!isStringLoadedInCode(input, length, offsets, methodsPos, methodCount, stringEntry)) {
            return input;
        }
        byte[] newBytes = RawClassReader.encodeModifiedUtf8(newStr);
        if (newBytes.length > 65535) {
            return FALLBACK;
        }
        int utfOff = offsets[utfEntry];
        int oldLen = RawClassReader.u2(input, utfOff + 1);
        int delta = newBytes.length - oldLen;
        // Everything refers to the entry by index, consolidate fully as bytes
        byte[] out = new byte[length + delta];
        System.arraycopy(input, 0, out, 0, utfOff + 1);
        RawClassReader.putU2(out, utfOff + 1, newBytes.length);
        System.arraycopy(newBytes, 0, out, utfOff + 3, newBytes.length);
        System.arraycopy(input, utfOff + 3 + oldLen, out, utfOff + 3 + newBytes.length, length - (utfOff + 3 + oldLen));
        return out;
    }

    // Whether anything but allowedStringEntry uses utfEntry
    // `true` when *ambiguous*
    private static boolean isUtfReferencedElsewhere(byte[] b, int length, int[] offsets, int cpCount, int pos,
            int utfEntry, int allowedStringEntry) {
        for (int i = 1; i < cpCount; i++) {
            if (i == allowedStringEntry) {
                continue;
            }
            int off = offsets[i];
            if (off == 0) {
                continue;
            }
            switch (b[off]) {
                case RawClassReader.TAG_CLASS, RawClassReader.TAG_STRING, RawClassReader.TAG_METHOD_TYPE,
                        RawClassReader.TAG_MODULE, RawClassReader.TAG_PACKAGE -> {
                    if (RawClassReader.u2(b, off + 1) == utfEntry) {
                        return true;
                    }
                }
                case RawClassReader.TAG_NAME_AND_TYPE -> {
                    if (RawClassReader.u2(b, off + 1) == utfEntry || RawClassReader.u2(b, off + 3) == utfEntry) {
                        return true;
                    }
                }
                default -> { }
            }
        }
        if (pos + 8 > length) {
            return true;
        }
        int ifaceCount = RawClassReader.u2(b, pos + 6);
        int cur = pos + 8 + ifaceCount * 2;
        // Fields, then methods
        for (int section = 0; section < 2; section++) {
            if (cur + 2 > length) {
                return true;
            }
            int count = RawClassReader.u2(b, cur);
            cur += 2;
            for (int i = 0; i < count; i++) {
                if (cur + 8 > length) {
                    return true;
                }
                if (RawClassReader.u2(b, cur + 2) == utfEntry || RawClassReader.u2(b, cur + 4) == utfEntry) {
                    return true;
                }
                int attrCount = RawClassReader.u2(b, cur + 6);
                int ap = cur + 8;
                for (int a = 0; a < attrCount; a++) {
                    int nameOff = attributeNameOffset(b, ap, length, offsets, cpCount, utfEntry);
                    if (nameOff == 0) {
                        return true;
                    }
                    int attrLen = RawClassReader.u4(b, ap + 2);
                    int payload = ap + 6;
                    if (section == 0 && RawClassReader.utf8Equals(b, nameOff, CONSTANT_VALUE_ATTR)) {
                        // A field's constant uses the string too
                        if (attrLen != 2 || RawClassReader.u2(b, payload) == allowedStringEntry) {
                            return true;
                        }
                    } else if (section == 1 && RawClassReader.utf8Equals(b, nameOff, CODE_ATTR)) {
                        if (codeSubAttrMayReferenceUtf(b, payload, attrLen, offsets, cpCount, utfEntry)) {
                            return true;
                        }
                    } else if (!isSafeAttributeWithoutUtf(b, nameOff)) {
                        return true;
                    }
                    ap = payload + attrLen;
                }
                cur = ap;
            }
        }
        if (cur + 2 > length) {
            return true;
        }
        int clsAttrCount = RawClassReader.u2(b, cur);
        int ap = cur + 2;
        for (int a = 0; a < clsAttrCount; a++) {
            int nameOff = attributeNameOffset(b, ap, length, offsets, cpCount, utfEntry);
            if (nameOff == 0) {
                return true;
            }
            int attrLen = RawClassReader.u4(b, ap + 2);
            int payload = ap + 6;
            if (RawClassReader.utf8Equals(b, nameOff, SOURCE_FILE_ATTR)) {
                if (attrLen != 2 || RawClassReader.u2(b, payload) == utfEntry) {
                    return true;
                }
            } else if (!isSafeAttributeWithoutUtf(b, nameOff)) {
                return true;
            }
            ap = payload + attrLen;
        }
        return false;
    }

    private static boolean codeSubAttrMayReferenceUtf(byte[] b, int payload, int attrLen, int[] offsets, int cpCount,
            int utfEntry) {
        if (attrLen < 12) {
            return true;
        }
        int codeLen = RawClassReader.u4(b, payload + 4);
        if (codeLen < 0 || codeLen > attrLen - 12) {
            return true;
        }
        int exPos = payload + 8 + codeLen;
        int exCount = RawClassReader.u2(b, exPos);
        int subPos = exPos + 2 + exCount * 8;
        int end = payload + attrLen;
        if (subPos + 2 > end) {
            return true;
        }
        int subCount = RawClassReader.u2(b, subPos);
        int sp = subPos + 2;
        for (int s = 0; s < subCount; s++) {
            int subNameOff = attributeNameOffset(b, sp, end, offsets, cpCount, utfEntry);
            if (subNameOff == 0) {
                return true;
            }
            int subLen = RawClassReader.u4(b, sp + 2);
            int subPayload = sp + 6;
            // Others, such as the local variable table, can hold UTF-8 indexes
            if (!RawClassReader.utf8Equals(b, subNameOff, LINE_NUMBER_TABLE_ATTR)
                    && !RawClassReader.utf8Equals(b, subNameOff, STACK_MAP_TABLE_ATTR)) {
                return true;
            }
            sp = subPayload + subLen;
        }
        return false;
    }

    /**
     * Offset of the name of the attribute at {@code ap}, or 0 if the attribute does not fit before {@code end},
     * its name is not a UTF-8 entry, or it is named by {@code utfEntry}.
     */
    private static int attributeNameOffset(byte[] b, int ap, int end, int[] offsets, int cpCount, int utfEntry) {
        if (ap + 6 > end) {
            return 0;
        }
        int nameIdx = RawClassReader.u2(b, ap);
        int attrLen = RawClassReader.u4(b, ap + 2);
        if (attrLen < 0 || attrLen > end - ap - 6 || nameIdx <= 0 || nameIdx >= cpCount || nameIdx == utfEntry) {
            return 0;
        }
        int nameOff = offsets[nameIdx];
        return nameOff != 0 && b[nameOff] == RawClassReader.TAG_UTF8 ? nameOff : 0;
    }

    /**
     * Attributes that never hold a UTF-8 index of their own
     */
    private static boolean isSafeAttributeWithoutUtf(byte[] b, int nameOff) {
        return RawClassReader.utf8Equals(b, nameOff, DEPRECATED_ATTR)
                || RawClassReader.utf8Equals(b, nameOff, SYNTHETIC_ATTR)
                || RawClassReader.utf8Equals(b, nameOff, EXCEPTIONS_ATTR)
                || RawClassReader.utf8Equals(b, nameOff, NEST_HOST_ATTR)
                || RawClassReader.utf8Equals(b, nameOff, NEST_MEMBERS_ATTR)
                || RawClassReader.utf8Equals(b, nameOff, PERMITTED_SUBCLASSES_ATTR)
                || RawClassReader.utf8Equals(b, nameOff, SOURCE_DEBUG_EXT_ATTR);
    }

    private static boolean isStringLoadedInCode(byte[] b, int length, int[] offsets, int methodsPos, int methodCount,
            int stringEntry) {
        int cur = methodsPos;
        for (int i = 0; i < methodCount; i++) {
            int attrCount = RawClassReader.u2(b, cur + 6);
            int ap = cur + 8;
            for (int a = 0; a < attrCount; a++) {
                int attrNameOff = offsets[RawClassReader.u2(b, ap)];
                int attrLen = RawClassReader.u4(b, ap + 2);
                int payload = ap + 6;
                if (attrNameOff != 0 && RawClassReader.utf8Equals(b, attrNameOff, CODE_ATTR)) {
                    int codeLen = RawClassReader.u4(b, payload + 4);
                    int codeStart = payload + 8;
                    int pc = 0;
                    while (pc < codeLen) {
                        int insnLen = RawClassReader.instructionLength(b, codeStart, codeLen, pc);
                        if (insnLen <= 0) {
                            return false;
                        }
                        int rawOp = b[codeStart + pc] & 0xFF;
                        if (rawOp == 18 && (b[codeStart + pc + 1] & 0xFF) == stringEntry) {
                            return true;
                        }
                        if (rawOp == 19 && RawClassReader.u2(b, codeStart + pc + 1) == stringEntry) {
                            return true;
                        }
                        pc += insnLen;
                    }
                }
                ap = payload + attrLen;
            }
            cur = ap;
        }
        return false;
    }

}
