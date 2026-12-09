/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.util;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Reads the constant pool and attributes from class bytes.
 * <p>
 * Each thread reuses its table of constant pool offsets. Substring searches read 8 bytes at a time.
 * Malformed input returns {@code false} or {@code -1} and never throws.
 */
public final class RawClassReader {

    public static final int MAGIC = 0xCAFEBABE;
    public static final int TAG_UTF8 = 1;
    public static final int TAG_INTEGER = 3;
    public static final int TAG_FLOAT = 4;
    public static final int TAG_LONG = 5;
    public static final int TAG_DOUBLE = 6;
    public static final int TAG_CLASS = 7;
    public static final int TAG_STRING = 8;
    public static final int TAG_FIELDREF = 9;
    public static final int TAG_METHODREF = 10;
    public static final int TAG_INTERFACE_METHODREF = 11;
    public static final int TAG_NAME_AND_TYPE = 12;
    public static final int TAG_METHOD_HANDLE = 15;
    public static final int TAG_METHOD_TYPE = 16;
    public static final int TAG_DYNAMIC = 17;
    public static final int TAG_INVOKE_DYNAMIC = 18;
    public static final int TAG_MODULE = 19;
    public static final int TAG_PACKAGE = 20;

    public static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    public static final long EACH_BYTE = 0x0101010101010101L;
    public static final long HIGH_BITS = 0x8080808080808080L;

    /**
     * Fixed instruction byte widths, -1 for variable-length (TABLESWITCH, LOOKUPSWITCH, WIDE), 0 for invalid.
     */
    private static final byte[] INSN_SIZE = new byte[256];
    private static final ThreadLocal<PoolIndex> CP_SCRATCH = ThreadLocal.withInitial(PoolIndex::new);
    private static final ThreadLocal<int[]> REF_SCRATCH = ThreadLocal.withInitial(() -> new int[1024]);

    static {
        byte[] sizes = INSN_SIZE;
        Arrays.fill(sizes, 0, 16, (byte) 1); // NOP .. DCONST_1
        sizes[16] = 2; // BIPUSH
        sizes[17] = 3; // SIPUSH
        sizes[18] = 2; // LDC
        sizes[19] = 3; // LDC_W
        sizes[20] = 3; // LDC2_W
        Arrays.fill(sizes, 21, 26, (byte) 2); // ILOAD .. ALOAD
        Arrays.fill(sizes, 26, 54, (byte) 1); // ILOAD_0 .. SALOAD
        Arrays.fill(sizes, 54, 59, (byte) 2); // ISTORE .. ASTORE
        Arrays.fill(sizes, 59, 132, (byte) 1); // ISTORE_0 .. LXOR
        sizes[132] = 3; // IINC
        Arrays.fill(sizes, 133, 153, (byte) 1); // I2L .. DCMPG
        Arrays.fill(sizes, 153, 169, (byte) 3); // IFEQ .. JSR
        sizes[169] = 2; // RET
        sizes[170] = -1; // TABLESWITCH
        sizes[171] = -1; // LOOKUPSWITCH
        Arrays.fill(sizes, 172, 178, (byte) 1); // IRETURN .. RETURN
        Arrays.fill(sizes, 178, 185, (byte) 3); // GETSTATIC .. INVOKESTATIC
        sizes[185] = 5; // INVOKEINTERFACE
        sizes[186] = 5; // INVOKEDYNAMIC
        sizes[187] = 3; // NEW
        sizes[188] = 2; // NEWARRAY
        sizes[189] = 3; // ANEWARRAY
        sizes[190] = 1; // ARRAYLENGTH
        sizes[191] = 1; // ATHROW
        sizes[192] = 3; // CHECKCAST
        sizes[193] = 3; // INSTANCEOF
        sizes[194] = 1; // MONITORENTER
        sizes[195] = 1; // MONITOREXIT
        sizes[196] = -1; // WIDE
        sizes[197] = 4; // MULTIANEWARRAY
        sizes[198] = 3; // IFNULL
        sizes[199] = 3; // IFNONNULL
        sizes[200] = 5; // GOTO_W
        sizes[201] = 5; // JSR_W
    }

    private RawClassReader() { }

    public static int u1(byte[] b, int at) {
        return b[at] & 0xFF;
    }

    public static int u2(byte[] b, int at) {
        return ((b[at] & 0xFF) << 8) | (b[at + 1] & 0xFF);
    }

    public static int s2(byte[] b, int at) {
        return (short) u2(b, at);
    }

    public static int u4(byte[] b, int at) {
        return (u2(b, at) << 16) | u2(b, at + 2);
    }

    public static long u8(byte[] b, int at) {
        return ((long) u4(b, at) << 32) | (u4(b, at + 4) & 0xFFFFFFFFL);
    }

    public static void putU2(byte[] b, int at, int value) {
        b[at] = (byte) (value >>> 8);
        b[at + 1] = (byte) value;
    }

    public static void putU4(byte[] b, int at, int value) {
        b[at] = (byte) (value >>> 24);
        b[at + 1] = (byte) (value >>> 16);
        b[at + 2] = (byte) (value >>> 8);
        b[at + 3] = (byte) value;
    }

    /**
     * Checks header magic and parses constant-pool offsets into a reusable thread-local array.
     *
     * @return the byte offset immediately after the constant pool (at {@code access_flags}), or {@code -1} if malformed
     */
    public static int indexPool(byte[] bytes, int length, int[] outOffsets) {
        PoolIndex pool = CP_SCRATCH.get();
        // The shared table may already describe these bytes
        if (outOffsets == pool.offsets) {
            if (pool.input == bytes && length == bytes.length) {
                return pool.end;
            }
            pool.input = null;
        }
        if (length < 10 || u4(bytes, 0) != MAGIC) {
            return -1;
        }
        int count = u2(bytes, 8);
        if (count < 1 || count > outOffsets.length) {
            return -1;
        }
        int offset = 10;
        for (int index = 1; index < count; index++) {
            if (offset >= length) {
                return -1;
            }
            outOffsets[index] = offset;
            int tag = bytes[offset];
            switch (tag) {
                case TAG_UTF8 -> {
                    if (offset + 3 > length) {
                        return -1;
                    }
                    int size = u2(bytes, offset + 1);
                    offset += 3;
                    if (size > length - offset) {
                        return -1;
                    }
                    offset += size;
                }
                case TAG_LONG, TAG_DOUBLE -> {
                    offset += 9;
                    if (offset > length) {
                        return -1;
                    }
                    // Long and double take two indexes, and the second is unused
                    if (++index < count) {
                        outOffsets[index] = 0;
                    }
                }
                case TAG_CLASS, TAG_STRING, TAG_METHOD_TYPE, TAG_MODULE, TAG_PACKAGE -> {
                    offset += 3;
                    if (offset > length) {
                        return -1;
                    }
                }
                case TAG_METHOD_HANDLE -> {
                    offset += 4;
                    if (offset > length) {
                        return -1;
                    }
                }
                case TAG_INTEGER, TAG_FLOAT, TAG_FIELDREF, TAG_METHODREF, TAG_INTERFACE_METHODREF, TAG_NAME_AND_TYPE,
                        TAG_DYNAMIC, TAG_INVOKE_DYNAMIC -> {
                    offset += 5;
                    if (offset > length) {
                        return -1;
                    }
                }
                default -> {
                    return -1;
                }
            }
        }
        return offset;
    }

    /**
     * Thread-local CP offset buffer sized for {@code count} entries. Never retained outside the current call frame.
     */
    public static int[] scratchFor(byte[] bytes, int length) {
        PoolIndex pool = CP_SCRATCH.get();
        int count = length < 10 ? 0 : u2(bytes, 8);
        if (pool.offsets.length < count) {
            pool.offsets = new int[Math.max(count, pool.offsets.length * 2)];
            pool.input = null;
        }
        return pool.offsets;
    }

    public static PoolIndex sharedPool() {
        return CP_SCRATCH.get();
    }

    /**
     * Thread-local secondary scratch array (e.g. ref-counts or flag marks) sized for {@code count} entries.
     */
    public static int[] refScratchFor(int count) {
        int[] scratch = REF_SCRATCH.get();
        if (scratch.length < count) {
            scratch = new int[Math.max(count, scratch.length * 2)];
            REF_SCRATCH.set(scratch);
        }
        return scratch;
    }

    public static String decodeUtf8(byte[] bytes, int entryOffset) {
        int len = u2(bytes, entryOffset + 1);
        int start = entryOffset + 3;
        boolean ascii = true;
        for (int i = start, end = start + len; i < end; i++) {
            if (bytes[i] < 0) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            return new String(bytes, start, len, StandardCharsets.ISO_8859_1);
        }
        return decodeModifiedUtf8(bytes, start, len);
    }

    /**
     * Encodes a Java {@link String} into JVMS §4.4.7 modified UTF-8 bytes.
     */
    public static byte[] encodeModifiedUtf8(String value) {
        int len = value.length();
        boolean ascii = true;
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c == 0 || c > 0x7F) {
                ascii = false;
                break;
            }
        }
        if (ascii) {
            byte[] out = new byte[len];
            for (int i = 0; i < len; i++) {
                out[i] = (byte) value.charAt(i);
            }
            return out;
        }
        int utfLen = 0;
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            // Char 0 = 2 bytes, encoded texts never hold a 0 byte
            if (c >= 0x0001 && c <= 0x007F) {
                utfLen++;
            } else if (c <= 0x07FF) {
                utfLen += 2;
            } else {
                utfLen += 3;
            }
        }
        byte[] out = new byte[utfLen];
        int p = 0;
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c >= 0x0001 && c <= 0x007F) {
                out[p++] = (byte) c;
            } else if (c <= 0x07FF) {
                out[p++] = (byte) (0xC0 | ((c >> 6) & 0x1F));
                out[p++] = (byte) (0x80 | (c & 0x3F));
            } else {
                out[p++] = (byte) (0xE0 | ((c >> 12) & 0x0F));
                out[p++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                out[p++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        return out;
    }

    public static boolean utf8Equals(byte[] bytes, int entryOffset, byte[] target) {
        int len = u2(bytes, entryOffset + 1);
        return len == target.length && Arrays.equals(bytes, entryOffset + 3, entryOffset + 3 + len, target, 0, len);
    }

    public static boolean utf8StartsWith(byte[] bytes, int from, int to, byte[] prefix) {
        return to - from >= prefix.length && Arrays.equals(bytes, from, from + prefix.length, prefix, 0, prefix.length);
    }

    /**
     * Searches {@code bytes[from..to)} for {@code needle}, 8 bytes at a time (SWAR).
     */
    public static boolean containsBytes(byte[] bytes, int from, int to, byte[] needle) {
        int needleLen = needle.length;
        if (needleLen == 0) {
            return true;
        }
        int span = to - from;
        if (span < needleLen) {
            return false;
        }
        if (needleLen == 1) {
            byte b = needle[0];
            for (int i = from; i < to; i++) {
                if (bytes[i] == b) {
                    return true;
                }
            }
            return false;
        }
        byte first = needle[0];
        byte last = needle[needleLen - 1];
        int limit = to - needleLen;
        if (to - from >= Long.BYTES && needleLen <= Long.BYTES * 4) {
            // Looks for the first byte in 8 positions at once
            long firstWord = EACH_BYTE * (first & 0xFF);
            int lastWordStart = to - Long.BYTES;
            for (int off = from;; off += Long.BYTES) {
                boolean isLast = off >= lastWordStart;
                // The last word overlaps the one before, nothing past the end is read
                if (isLast) {
                    off = lastWordStart;
                }
                long word = (long) LONGS.get(bytes, off);
                // A matching byte is 0 in x, and the subtraction sets its high bit
                // But that allows the byte to be flagged after a match
                // Each hit needs to be compared in full
                long x = word ^ firstWord;
                long hits = (x - EACH_BYTE) & ~x & HIGH_BITS;
                while (hits != 0) {
                    int pos = off + (Long.numberOfTrailingZeros(hits) >>> 3);
                    if (pos <= limit
                            && bytes[pos + needleLen - 1] == last
                            && Arrays.equals(bytes, pos, pos + needleLen, needle, 0, needleLen)) {
                        return true;
                    }
                    // Drops the lowest hit
                    hits &= hits - 1;
                }
                if (isLast) {
                    return false;
                }
            }
        }
        for (int i = from; i <= limit; i++) {
            if (bytes[i] == first
                    && bytes[i + needleLen - 1] == last
                    && Arrays.equals(bytes, i, i + needleLen, needle, 0, needleLen)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Zero-parse replacement for {@code ClassFile.parse(bytes).constantPool()} class-entry checks.
     * Visits every {@code CONSTANT_Class} entry's internal name, stopping early if {@code predicate} returns {@code false}.
     */
    public static boolean allClassEntriesMatch(byte[] bytes, Predicate<String> predicate) {
        int length = bytes.length;
        int[] scratch = scratchFor(bytes, length);
        int afterPool = indexPool(bytes, length, scratch);
        if (afterPool < 0) {
            return false;
        }
        int count = u2(bytes, 8);
        // Copy offsets before invoking predicate, which may cause re-entrancy
        int[] offsets = Arrays.copyOf(scratch, count);
        for (int i = 1; i < count; i++) {
            int off = offsets[i];
            if (off != 0 && bytes[off] == TAG_CLASS) {
                String name = readClassName(bytes, offsets, count, i);
                if (name == null || !predicate.test(name)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Fast check for {@code CONSTANT_Class} entries directly without building a {@code ClassModel}.
     */
    public static boolean forEachClassEntry(byte[] bytes, Consumer<String> consumer) {
        return allClassEntriesMatch(bytes, name -> {
            consumer.accept(name);
            return true;
        });
    }

    /**
     * Returns the internal name of {@code this_class}, or {@code null} if malformed.
     */
    public static @Nullable String readThisClassName(byte[] bytes) {
        int length = bytes.length;
        int[] offsets = scratchFor(bytes, length);
        int afterPool = indexPool(bytes, length, offsets);
        if (afterPool < 0 || afterPool + 4 > length) {
            return null;
        }
        int count = u2(bytes, 8);
        int thisIdx = u2(bytes, afterPool + 2);
        return readClassName(bytes, offsets, count, thisIdx);
    }

    public static @Nullable String readClassName(byte[] bytes, int[] offsets, int count, int classIndex) {
        if (classIndex <= 0 || classIndex >= count) {
            return null;
        }
        int clsOff = offsets[classIndex];
        if (clsOff == 0 || bytes[clsOff] != TAG_CLASS) {
            return null;
        }
        return utf8At(bytes, offsets, count, u2(bytes, clsOff + 1));
    }

    /**
     * Returns the text of the UTF-8 entry at {@code index}, or {@code null} if there is none.
     */
    public static @Nullable String utf8At(byte[] bytes, int[] offsets, int count, int index) {
        if (index <= 0 || index >= count) {
            return null;
        }
        int at = offsets[index];
        return at == 0 || bytes[at] != TAG_UTF8 ? null : decodeUtf8(bytes, at);
    }

    /**
     * Computes the exact byte length of the JVM instruction at {@code codeStart + pc}.
     *
     * @return byte length (>= 1), or {@code -1} if invalid/truncated
     */
    public static int instructionLength(byte[] bytes, int codeStart, int codeLength, int pc) {
        if (pc < 0 || pc >= codeLength) {
            return -1;
        }
        int at = codeStart + pc;
        int opcode = bytes[at] & 0xFF;
        int fixed = INSN_SIZE[opcode];
        if (fixed > 0) {
            return pc + fixed <= codeLength ? fixed : -1;
        }
        if (fixed == 0) {
            return -1;
        }
        if (opcode == 196) { // WIDE
            if (pc + 2 > codeLength) {
                return -1;
            }
            int widened = bytes[at + 1] & 0xFF;
            int len = widened == 132 ? 6 : 4; // IINC widened is 6 bytes, others 4
            return pc + len <= codeLength ? len : -1;
        }
        // A switch pads its operands to a multiple of 4 from the start of the code
        int padding = (4 - ((pc + 1) & 3)) & 3;
        int tablePos = pc + 1 + padding;
        if (opcode == 170) { // TABLESWITCH
            // Default, low and high, then 4 bytes per value
            if (tablePos + 12 > codeLength) {
                return -1;
            }
            int low = u4(bytes, codeStart + tablePos + 4);
            int high = u4(bytes, codeStart + tablePos + 8);
            if (high < low) {
                return -1;
            }
            long jumpBytes = ((long) high - low + 1L) * 4L;
            long total = (tablePos - pc) + 12L + jumpBytes;
            return total > 0 && pc + total <= codeLength ? (int) total : -1;
        }
        if (opcode == 171) { // LOOKUPSWITCH
            // Default and pair count, then 8 bytes per pair
            if (tablePos + 8 > codeLength) {
                return -1;
            }
            int npairs = u4(bytes, codeStart + tablePos + 4);
            if (npairs < 0) {
                return -1;
            }
            long total = (tablePos - pc) + 8L + (long) npairs * 8L;
            return total > 0 && pc + total <= codeLength ? (int) total : -1;
        }
        return -1;
    }

    /**
     * Skips a JVMS attributes table starting at {@code pos} (pointing at {@code attributes_count}).
     *
     * @return offset immediately after the table, or {@code -1} if malformed
     */
    public static int skipAttributes(byte[] bytes, int length, int pos) {
        if (pos + 2 > length) {
            return -1;
        }
        int count = u2(bytes, pos);
        pos += 2;
        for (int i = 0; i < count; i++) {
            if (pos + 6 > length) {
                return -1;
            }
            int attrLen = u4(bytes, pos + 2);
            if (attrLen < 0 || attrLen > length - pos - 6) {
                return -1;
            }
            pos += 6 + attrLen;
        }
        return pos;
    }

    /**
     * Decodes JVMS §4.4.7 modified UTF-8.
     */
    static String decodeModifiedUtf8(byte[] bytes, int start, int len) {
        char[] chars = new char[len];
        int out = 0;
        int end = start + len;
        int i = start;
        while (i < end) {
            int b = bytes[i] & 0xFF;
            if (b < 0x80) {
                chars[out++] = (char) b;
                i++;
            } else if ((b & 0xE0) == 0xC0 && i + 1 < end) {
                int b2 = bytes[i + 1] & 0xFF;
                chars[out++] = (char) (((b & 0x1F) << 6) | (b2 & 0x3F));
                i += 2;
            } else if ((b & 0xF0) == 0xE0 && i + 2 < end) {
                int b2 = bytes[i + 1] & 0xFF;
                int b3 = bytes[i + 2] & 0xFF;
                chars[out++] = (char) (((b & 0x0F) << 12) | ((b2 & 0x3F) << 6) | (b3 & 0x3F));
                i += 3;
            } else {
                // Fallback for malformed sequences
                return new String(bytes, start, len, StandardCharsets.UTF_8);
            }
        }
        return new String(chars, 0, out);
    }

    /**
     * A group shares offsets while its input stays unchanged. Nested reads may evict the index.
     */
    public static final class PoolIndex implements AutoCloseable {

        private int[] offsets = new int[1024];
        private byte @Nullable [] input;
        private int end;

        private PoolIndex() { }

        /**
         * Indexes the whole of {@code bytes}, unless it did so last.
         *
         * @return the offsets {@link #indexPool} fills, or null when the constant pool is malformed
         */
        public int @Nullable [] index(byte[] bytes) {
            if (input != bytes) {
                end = indexPool(bytes, bytes.length, scratchFor(bytes, bytes.length));
                input = bytes;
            }
            return end >= 0 ? offsets : null;
        }

        @Override
        public void close() {
            input = null;
        }

    }

}
