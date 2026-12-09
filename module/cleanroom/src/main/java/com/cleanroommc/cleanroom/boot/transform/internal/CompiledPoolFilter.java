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

import com.cleanroommc.cleanroom.boot.util.RawClassReader;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * Matches constant-pool entries directly against class bytes. Immutable.
 * Supports boolean combinations, exact UTF-8 sets, prefixes, substrings, strings, class entries and member references.
 */
public abstract sealed class CompiledPoolFilter {

    public static final CompiledPoolFilter ANY = new Constant(true);
    public static final CompiledPoolFilter NONE = new Constant(false);

    public static CompiledPoolFilter majorVersion(int major) {
        return new MajorVersion(major);
    }

    public static CompiledPoolFilter utf8(String value) {
        return new SingleUtf8(RawClassReader.encodeModifiedUtf8(value));
    }

    public static CompiledPoolFilter utf8Any(String[] values) {
        if (values.length == 0) {
            return NONE;
        }
        if (values.length == 1) {
            return utf8(values[0]);
        }
        return new Utf8Set(values, false);
    }

    public static CompiledPoolFilter utf8All(String[] values) {
        if (values.length == 0) {
            return ANY;
        }
        if (values.length == 1) {
            return utf8(values[0]);
        }
        return new Utf8Set(values, true);
    }

    public static CompiledPoolFilter stringLiteral(String value) {
        return new Utf8Entry(RawClassReader.TAG_STRING, RawClassReader.encodeModifiedUtf8(value));
    }

    public static CompiledPoolFilter classEntry(String internalName) {
        return new Utf8Entry(RawClassReader.TAG_CLASS, RawClassReader.encodeModifiedUtf8(internalName));
    }

    public static CompiledPoolFilter memberRef(String ownerInternalName, String memberName, String memberDescriptor,
            boolean isMethod) {
        return new MemberRef(RawClassReader.encodeModifiedUtf8(ownerInternalName),
                RawClassReader.encodeModifiedUtf8(memberName),
                memberDescriptor.isEmpty() ? null : RawClassReader.encodeModifiedUtf8(memberDescriptor), isMethod);
    }

    public static CompiledPoolFilter prefix(String value) {
        return new Substring(RawClassReader.encodeModifiedUtf8(value), true);
    }

    public static CompiledPoolFilter substring(String value) {
        return new Substring(RawClassReader.encodeModifiedUtf8(value), false);
    }

    public static CompiledPoolFilter anySubstring(String[] values) {
        if (values.length == 0) {
            return NONE;
        }
        if (values.length == 1) {
            return substring(values[0]);
        }
        return new MultiSubstring(values);
    }

    public static CompiledPoolFilter and(CompiledPoolFilter a, CompiledPoolFilter b) {
        if (a == NONE || b == NONE) {
            return NONE;
        }
        if (a == ANY) {
            return b;
        }
        if (b == ANY) {
            return a;
        }
        return new And(a, b);
    }

    public static CompiledPoolFilter or(CompiledPoolFilter a, CompiledPoolFilter b) {
        if (a == ANY || b == ANY) {
            return ANY;
        }
        if (a == NONE) {
            return b;
        }
        if (b == NONE) {
            return a;
        }
        return new Or(a, b);
    }

    public static CompiledPoolFilter not(CompiledPoolFilter inner) {
        if (inner == ANY) {
            return NONE;
        }
        if (inner == NONE) {
            return ANY;
        }
        if (inner instanceof Not n) {
            return n.inner;
        }
        return new Not(inner);
    }

    public boolean matches(byte[] bytes, int length) {
        int[] offsets = RawClassReader.scratchFor(bytes, length);
        return RawClassReader.indexPool(bytes, length, offsets) >= 0
                && matchesIndexed(bytes, length, offsets, RawClassReader.u2(bytes, 8));
    }

    public final boolean matches(byte[] bytes) {
        return matches(bytes, bytes.length);
    }

    /**
     * As {@link #matches(byte[])}, and a pool kept over several filters indexes the class once.
     */
    public final boolean matches(RawClassReader.PoolIndex pool, byte[] bytes) {
        int[] offsets = pool.index(bytes);
        return offsets != null && matchesIndexed(bytes, bytes.length, offsets, RawClassReader.u2(bytes, 8));
    }

    /**
     * Evaluates this filter using an already-indexed constant pool (avoids re-indexing when testing multiple filters).
     */
    abstract boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count);

    private static final class Constant extends CompiledPoolFilter {

        private final boolean value;

        Constant(boolean value) {
            this.value = value;
        }

        @Override
        public boolean matches(byte[] bytes, int length) {
            return value;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            return value;
        }

    }

    private static final class MajorVersion extends CompiledPoolFilter {

        private final int major;

        MajorVersion(int major) {
            this.major = major;
        }

        @Override
        public boolean matches(byte[] bytes, int length) {
            return length >= 10
                    && RawClassReader.u4(bytes, 0) == RawClassReader.MAGIC
                    && RawClassReader.u2(bytes, 6) == major;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            return RawClassReader.u2(bytes, 6) == major;
        }

    }

    private static final class SingleUtf8 extends CompiledPoolFilter {

        private final byte[] target;

        SingleUtf8(byte[] target) {
            this.target = target;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            int targetLen = target.length;
            byte first = targetLen > 0 ? target[0] : 0;
            for (int i = 1; i < count; i++) {
                int off = offsets[i];
                if (off != 0 && bytes[off] == RawClassReader.TAG_UTF8) {
                    int size = RawClassReader.u2(bytes, off + 1);
                    if (size == targetLen
                            && (targetLen == 0
                                    || (bytes[off + 3] == first
                                            && Arrays.equals(bytes, off + 3, off + 3 + size, target, 0, targetLen)))) {
                        return true;
                    }
                }
            }
            return false;
        }

    }

    private static final class Utf8Set extends CompiledPoolFilter {

        private final byte[][] needles;
        private final boolean requireAll;
        // One bit for each length a needle has, where 63 and longer share a bit
        private final long lengthMask;
        // Open-addressed needle indexes plus one
        private final int[] slots;
        private final int slotMask;

        Utf8Set(String[] values, boolean requireAll) {
            this.needles = new byte[values.length][];
            long mask = 0L;
            int tableSize = Integer.highestOneBit(Math.max(8, values.length * 2 - 1)) << 1;
            int[] table = new int[tableSize];
            int tableMask = tableSize - 1;
            for (int i = 0; i < values.length; i++) {
                byte[] encoded = RawClassReader.encodeModifiedUtf8(values[i]);
                needles[i] = encoded;
                mask |= 1L << Math.min(encoded.length, 63);
                int h = hash(encoded, 0, encoded.length) & tableMask;
                while (table[h] != 0) {
                    h = (h + 1) & tableMask;
                }
                table[h] = i + 1;
            }
            this.requireAll = requireAll;
            this.lengthMask = mask;
            this.slots = table;
            this.slotMask = tableMask;
        }

        // Four cheap samples, since find compares every byte anyway
        private static int hash(byte[] b, int off, int len) {
            if (len == 0) {
                return 0;
            }
            return ((len * 31 + b[off]) * 31 + b[off + len - 1]) * 31 + b[off + (len >>> 1)];
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            int remaining = requireAll ? needles.length : 1;
            // The needles found so far, in one long when there are 64 or fewer
            long seen = 0L;
            boolean[] seenLarge = requireAll && needles.length > 64 ? new boolean[needles.length] : null;
            for (int i = 1; i < count; i++) {
                int off = offsets[i];
                if (off != 0 && bytes[off] == RawClassReader.TAG_UTF8) {
                    int size = RawClassReader.u2(bytes, off + 1);
                    int hit = find(bytes, off + 3, size);
                    if (hit >= 0) {
                        if (!requireAll) {
                            return true;
                        }
                        boolean fresh;
                        if (seenLarge == null) {
                            long bit = 1L << hit;
                            fresh = (seen & bit) == 0;
                            seen |= bit;
                        } else {
                            fresh = !seenLarge[hit];
                            seenLarge[hit] = true;
                        }
                        if (fresh && --remaining == 0) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

        private int find(byte[] bytes, int off, int len) {
            if ((lengthMask & (1L << Math.min(len, 63))) == 0) {
                return -1;
            }
            int h = hash(bytes, off, len) & slotMask;
            while (true) {
                int entry = slots[h];
                if (entry == 0) {
                    return -1;
                }
                byte[] needle = needles[entry - 1];
                if (needle.length == len && Arrays.equals(bytes, off, off + len, needle, 0, len)) {
                    return entry - 1;
                }
                h = (h + 1) & slotMask;
            }
        }

    }

    private static final class Substring extends CompiledPoolFilter {

        private final byte[] needle;
        private final boolean prefixOnly;

        Substring(byte[] needle, boolean prefixOnly) {
            this.needle = needle;
            this.prefixOnly = prefixOnly;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            int needleLen = needle.length;
            for (int i = 1; i < count; i++) {
                int off = offsets[i];
                if (off != 0 && bytes[off] == RawClassReader.TAG_UTF8) {
                    int size = RawClassReader.u2(bytes, off + 1);
                    if (size >= needleLen
                            && (prefixOnly
                                    ? RawClassReader.utf8StartsWith(bytes, off + 3, off + 3 + size, needle)
                                    : RawClassReader.containsBytes(bytes, off + 3, off + 3 + size, needle))) {
                        return true;
                    }
                }
            }
            return false;
        }

    }

    private static final class MultiSubstring extends CompiledPoolFilter {

        private final byte[][] needles;
        // Each needle is searched for by its rarest byte, the anchor
        private final int[] anchorPos;
        private final byte[] anchorByte;
        private final long[] anchorWord;
        private final int minLen;

        MultiSubstring(String[] values) {
            int count = values.length;
            byte[][] encoded = new byte[count][];
            int[] positions = new int[count];
            byte[] anchors = new byte[count];
            long[] words = new long[count];
            int min = Integer.MAX_VALUE;
            for (int i = 0; i < count; i++) {
                byte[] needle = RawClassReader.encodeModifiedUtf8(values[i]);
                encoded[i] = needle;
                if (needle.length < min) {
                    min = needle.length;
                }
                if (needle.length > 0) {
                    int pos = chooseAnchor(needle);
                    byte anchor = needle[pos];
                    positions[i] = pos;
                    anchors[i] = anchor;
                    words[i] = RawClassReader.EACH_BYTE * (anchor & 0xFF);
                }
            }
            this.needles = encoded;
            this.anchorPos = positions;
            this.anchorByte = anchors;
            this.anchorWord = words;
            this.minLen = min == Integer.MAX_VALUE ? 0 : min;
        }

        private static int chooseAnchor(byte[] needle) {
            int bestPos = 0;
            int bestScore = anchorScore(needle[0] & 0xFF);
            for (int i = 1; i < needle.length; i++) {
                int score = anchorScore(needle[i] & 0xFF);
                if (score < bestScore) {
                    bestScore = score;
                    bestPos = i;
                }
            }
            return bestPos;
        }

        // A rough guess at how common a byte is in names and descriptors, with 3 the most common
        private static int anchorScore(int b) {
            return switch (b) {
                case 'a', 'e', 'i', 'o', 'n', 't', 'r', 's', 'l', '/', 'L', ';', '(', ')', '_' -> 3;
                case 'c', 'd', 'g', 'm', 'p', 'u', 'A', 'C', 'I', 'J', 'M', 'O', 'S', 'T', 'V', 'Z', '$', '.', '[' -> 2;
                case 'b', 'f', 'h', 'j', 'v', 'w', 'y' -> 1;
                default -> 0;
            };
        }

        private static boolean matchAt(byte[] bytes, int start, int end, int candidate, byte[] needle) {
            int needleLength = needle.length;
            return candidate >= start
                    && candidate + needleLength <= end
                    && bytes[candidate] == needle[0]
                    && Arrays.equals(bytes, candidate, candidate + needleLength, needle, 0, needleLength);
        }

        private static boolean checkHits(byte[] bytes, int start, int end, int off, long hits, byte[] needle,
                int anchorOffset) {
            while (hits != 0L) {
                // Where the needle would start, given where its anchor is
                int candidate = off + (Long.numberOfTrailingZeros(hits) >>> 3) - anchorOffset;
                if (matchAt(bytes, start, end, candidate, needle)) {
                    return true;
                }
                hits &= hits - 1L;
            }
            return false;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            for (int i = 1; i < count; i++) {
                int off = offsets[i];
                if (off != 0 && bytes[off] == RawClassReader.TAG_UTF8) {
                    int size = RawClassReader.u2(bytes, off + 1);
                    if (matchesSlice(bytes, off + 3, size)) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean matchesSlice(byte[] bytes, int start, int size) {
            if (size < minLen) {
                return false;
            }
            if (minLen == 0) {
                return true;
            }
            int end = start + size;
            int count = needles.length;
            // Two needles are checked side by side, without the loop over all of them
            if (count == 2) {
                byte[] firstNeedle = needles[0];
                byte[] secondNeedle = needles[1];
                int firstPos = anchorPos[0];
                int secondPos = anchorPos[1];
                if (size >= Long.BYTES) {
                    long firstWord = anchorWord[0];
                    long secondWord = anchorWord[1];
                    int lastWordStart = end - Long.BYTES;
                    for (int off = start;; off += Long.BYTES) {
                        boolean isLast = off >= lastWordStart;
                        if (isLast) {
                            off = lastWordStart;
                        }
                        long word = (long) RawClassReader.LONGS.get(bytes, off);
                        // The same zero byte test as RawClassReader.containsBytes
                        long x0 = word ^ firstWord;
                        long h0 = (x0 - RawClassReader.EACH_BYTE) & ~x0 & RawClassReader.HIGH_BITS;
                        long x1 = word ^ secondWord;
                        long h1 = (x1 - RawClassReader.EACH_BYTE) & ~x1 & RawClassReader.HIGH_BITS;
                        if ((h0 | h1) != 0L) {
                            if (h0 != 0L && checkHits(bytes, start, end, off, h0, firstNeedle, firstPos)) {
                                return true;
                            }
                            if (h1 != 0L && checkHits(bytes, start, end, off, h1, secondNeedle, secondPos)) {
                                return true;
                            }
                        }
                        if (isLast) {
                            return false;
                        }
                    }
                }
                byte firstAnchor = anchorByte[0];
                byte secondAnchor = anchorByte[1];
                for (int i = start; i < end; i++) {
                    byte b = bytes[i];
                    if (b == firstAnchor && matchAt(bytes, start, end, i - firstPos, firstNeedle)) {
                        return true;
                    }
                    if (b == secondAnchor && matchAt(bytes, start, end, i - secondPos, secondNeedle)) {
                        return true;
                    }
                }
                return false;
            }
            if (size >= Long.BYTES) {
                int lastWordStart = end - Long.BYTES;
                for (int off = start;; off += Long.BYTES) {
                    boolean isLast = off >= lastWordStart;
                    if (isLast) {
                        off = lastWordStart;
                    }
                    long word = (long) RawClassReader.LONGS.get(bytes, off);
                    for (int k = 0; k < count; k++) {
                        long x = word ^ anchorWord[k];
                        long hits = (x - RawClassReader.EACH_BYTE) & ~x & RawClassReader.HIGH_BITS;
                        if (hits != 0L && checkHits(bytes, start, end, off, hits, needles[k], anchorPos[k])) {
                            return true;
                        }
                    }
                    if (isLast) {
                        return false;
                    }
                }
            }
            for (int i = start; i < end; i++) {
                byte b = bytes[i];
                for (int k = 0; k < count; k++) {
                    if (b == anchorByte[k] && matchAt(bytes, start, end, i - anchorPos[k], needles[k])) {
                        return true;
                    }
                }
            }
            return false;
        }

    }

    private static final class Utf8Entry extends CompiledPoolFilter {

        private final int tag;
        private final byte[] target;

        Utf8Entry(int tag, byte[] target) {
            this.tag = tag;
            this.target = target;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            for (int i = 1; i < count; i++) {
                int off = offsets[i];
                if (off != 0 && bytes[off] == tag) {
                    int utfIdx = RawClassReader.u2(bytes, off + 1);
                    if (utfIdx > 0 && utfIdx < count) {
                        int utfOff = offsets[utfIdx];
                        if (utfOff != 0
                                && bytes[utfOff] == RawClassReader.TAG_UTF8
                                && RawClassReader.utf8Equals(bytes, utfOff, target)) {
                            return true;
                        }
                    }
                }
            }
            return false;
        }

    }

    private static final class MemberRef extends CompiledPoolFilter {

        private final byte[] owner;
        private final byte[] name;
        private final byte @Nullable [] descriptor;
        private final boolean isMethod;

        MemberRef(byte[] owner, byte[] name, byte @Nullable [] descriptor, boolean isMethod) {
            this.owner = owner;
            this.name = name;
            this.descriptor = descriptor;
            this.isMethod = isMethod;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            for (int i = 1; i < count; i++) {
                int off = offsets[i];
                if (off == 0) {
                    continue;
                }
                int tag = bytes[off];
                boolean rightKind = isMethod
                        ? (tag == RawClassReader.TAG_METHODREF || tag == RawClassReader.TAG_INTERFACE_METHODREF)
                        : tag == RawClassReader.TAG_FIELDREF;
                if (!rightKind) {
                    continue;
                }
                int clsIdx = RawClassReader.u2(bytes, off + 1);
                int natIdx = RawClassReader.u2(bytes, off + 3);
                if (clsIdx <= 0 || clsIdx >= count || natIdx <= 0 || natIdx >= count) {
                    continue;
                }
                int clsOff = offsets[clsIdx];
                int natOff = offsets[natIdx];
                if (clsOff == 0
                        || natOff == 0
                        || bytes[clsOff] != RawClassReader.TAG_CLASS
                        || bytes[natOff] != RawClassReader.TAG_NAME_AND_TYPE) {
                    continue;
                }
                int ownerUtf = RawClassReader.u2(bytes, clsOff + 1);
                int nameUtf = RawClassReader.u2(bytes, natOff + 1);
                if (ownerUtf <= 0 || ownerUtf >= count || nameUtf <= 0 || nameUtf >= count) {
                    continue;
                }
                int ownerOff = offsets[ownerUtf];
                int nameOff = offsets[nameUtf];
                if (ownerOff == 0
                        || nameOff == 0
                        || bytes[ownerOff] != RawClassReader.TAG_UTF8
                        || bytes[nameOff] != RawClassReader.TAG_UTF8) {
                    continue;
                }
                if (!RawClassReader.utf8Equals(bytes, ownerOff, owner)
                        || !RawClassReader.utf8Equals(bytes, nameOff, name)) {
                    continue;
                }
                if (descriptor != null) {
                    int descUtf = RawClassReader.u2(bytes, natOff + 3);
                    if (descUtf <= 0 || descUtf >= count) {
                        continue;
                    }
                    int descOff = offsets[descUtf];
                    if (descOff == 0
                            || bytes[descOff] != RawClassReader.TAG_UTF8
                            || !RawClassReader.utf8Equals(bytes, descOff, descriptor)) {
                        continue;
                    }
                }
                return true;
            }
            return false;
        }

    }

    private static final class And extends CompiledPoolFilter {

        private final CompiledPoolFilter left;
        private final CompiledPoolFilter right;

        And(CompiledPoolFilter left, CompiledPoolFilter right) {
            this.left = left;
            this.right = right;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            return left.matchesIndexed(bytes, length, offsets, count)
                    && right.matchesIndexed(bytes, length, offsets, count);
        }

    }

    private static final class Or extends CompiledPoolFilter {

        private final CompiledPoolFilter left;
        private final CompiledPoolFilter right;

        Or(CompiledPoolFilter left, CompiledPoolFilter right) {
            this.left = left;
            this.right = right;
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            return left.matchesIndexed(bytes, length, offsets, count)
                    || right.matchesIndexed(bytes, length, offsets, count);
        }

    }

    private static final class Not extends CompiledPoolFilter {

        final CompiledPoolFilter inner;

        Not(CompiledPoolFilter inner) {
            this.inner = inner;
        }

        @Override
        public boolean matches(byte[] bytes, int length) {
            return !inner.matches(bytes, length);
        }

        @Override
        boolean matchesIndexed(byte[] bytes, int length, int[] offsets, int count) {
            return !inner.matchesIndexed(bytes, length, offsets, count);
        }

    }

}
