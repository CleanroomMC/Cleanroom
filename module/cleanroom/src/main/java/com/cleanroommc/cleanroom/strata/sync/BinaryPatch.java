/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.sync;

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.vectra.api.map.longs.Long2IntMap;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Encodes and applies binary deltas for Strata sync.
 */
public final class BinaryPatch {

    private static final int BLOCK = 64;
    private static final int OP_COPY = 0;
    private static final int OP_LITERAL = 1;
    private static final long ROLL_BASE = 0x9E3779B97F4A7C15L;
    // ROLL_BASE to the power of BLOCK, which takes the oldest byte out of the hash
    private static final long ROLL_HIGH;
    private static final VarHandle LONGS = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    static {
        long power = 1L;
        for (int i = 0; i < BLOCK; i++) {
            power *= ROLL_BASE;
        }
        ROLL_HIGH = power;
    }

    private BinaryPatch() { }

    // Writes the new length, the shared prefix and suffix lengths, the op count, then the ops
    // A copy op is an old offset and a length, and a literal op is a length and its bytes
    public static byte[] diff(byte[] oldBytes, byte[] newBytes) {
        int oldLen = oldBytes.length;
        int newLen = newBytes.length;
        int minLen = Math.min(oldLen, newLen);
        int prefix = Arrays.mismatch(oldBytes, 0, minLen, newBytes, 0, minLen);
        if (prefix < 0) {
            prefix = minLen;
        }
        int suffix = suffixMatch(oldBytes, oldLen, newBytes, newLen, prefix);

        int oldMidEnd = oldLen - suffix;
        int newMidEnd = newLen - suffix;
        int newMidLen = newMidEnd - prefix;
        int oldMidLen = oldMidEnd - prefix;

        BytesWriter out = new BytesWriter(Math.clamp(32 + newMidLen, 256, 4096));
        out.varUnsignedInt(newLen);
        out.varUnsignedInt(prefix);
        out.varUnsignedInt(suffix);

        if (newMidLen <= 0) {
            out.varUnsignedInt(0);
            return out.toArray();
        }
        // No room for a whole block to match, so the middle is sent as it is
        if (oldMidLen < BLOCK || newMidLen < BLOCK) {
            out.varUnsignedInt(1);
            out.int8(OP_LITERAL).varUnsignedInt(newMidLen).raw(newBytes, prefix, newMidLen);
            return out.toArray();
        }

        // Indexes the old middle's blocks by hash, then looks for them at every offset of the new one
        Long2IntMap blocks = Long2IntMap.create(Math.max(16, oldMidLen / BLOCK));
        for (int pos = prefix; pos + BLOCK <= oldMidEnd; pos += BLOCK) {
            blocks.putIfAbsent(rollHash(oldBytes, pos), pos);
        }
        BytesWriter ops = new BytesWriter(Math.clamp(newMidLen + 32, 256, 4096));
        int opCount = 0;
        int litStart = prefix;
        int pos = prefix;
        long hash = rollHash(newBytes, pos);
        while (pos + BLOCK <= newMidEnd) {
            int match = blocks.getOrDefault(hash, -1);
            if (match >= 0 && Arrays.equals(oldBytes, match, match + BLOCK, newBytes, pos, pos + BLOCK)) {
                if (pos > litStart) {
                    int litLen = pos - litStart;
                    ops.int8(OP_LITERAL).varUnsignedInt(litLen).raw(newBytes, litStart, litLen);
                    opCount++;
                }
                // Extends the match past its block
                int len = BLOCK;
                while (match + len < oldMidEnd
                        && pos + len < newMidEnd
                        && oldBytes[match + len] == newBytes[pos + len]) {
                    len++;
                }
                ops.int8(OP_COPY).varUnsignedInt(match).varUnsignedInt(len);
                opCount++;
                pos += len;
                litStart = pos;
                if (pos + BLOCK <= newMidEnd) {
                    hash = rollHash(newBytes, pos);
                }
            } else {
                if (pos + 1 + BLOCK <= newMidEnd) {
                    // Slides one byte on, dropping the oldest and adding the next
                    hash = hash * ROLL_BASE - (newBytes[pos] & 0xFF) * ROLL_HIGH + (newBytes[pos + BLOCK] & 0xFF);
                }
                pos++;
            }
        }
        if (litStart < newMidEnd) {
            int litLen = newMidEnd - litStart;
            ops.int8(OP_LITERAL).varUnsignedInt(litLen).raw(newBytes, litStart, litLen);
            opCount++;
        }
        out.varUnsignedInt(opCount);
        out.append(ops);
        return out.toArray();
    }

    public static byte[] apply(byte[] oldBytes, byte[] patch, int maxLength) {
        BytesReader in = new BytesReader(patch);
        int newLen = in.varUnsignedInt();
        if (newLen < 0 || newLen > maxLength) {
            throw new IllegalArgumentException("Binary patch declares " + newLen + " bytes, over " + maxLength);
        }
        int prefix = in.varUnsignedInt();
        int suffix = in.varUnsignedInt();
        if (prefix < 0
                || suffix < 0
                || prefix > oldBytes.length
                || suffix > oldBytes.length - prefix
                || prefix > newLen
                || suffix > newLen - prefix) {
            throw new IllegalArgumentException("Binary patch prefix/suffix out of bounds");
        }
        byte[] out = new byte[newLen];
        if (prefix > 0) {
            System.arraycopy(oldBytes, 0, out, 0, prefix);
        }
        // A patch comes over the network, so every range is checked before its copy
        int opCount = in.varUnsignedInt();
        int writePos = prefix;
        int limit = newLen - suffix;
        for (int i = 0; i < opCount; i++) {
            int op = in.byteValue() & 0xFF;
            if (op == OP_COPY) {
                int oldOff = in.varUnsignedInt();
                int len = in.varUnsignedInt();
                if (oldOff < 0 || len < 0 || oldOff > oldBytes.length - len || len > limit - writePos) {
                    throw new IllegalArgumentException("Binary patch copy out of bounds");
                }
                System.arraycopy(oldBytes, oldOff, out, writePos, len);
                writePos += len;
            } else if (op == OP_LITERAL) {
                int len = in.varUnsignedInt();
                if (len < 0 || len > limit - writePos || len > in.remaining()) {
                    throw new IllegalArgumentException("Binary patch literal out of bounds");
                }
                in.read(out, writePos, len);
                writePos += len;
            } else {
                throw new IllegalArgumentException("Unknown binary patch opcode " + op);
            }
        }
        if (writePos != limit) {
            throw new IllegalArgumentException("Binary patch wrote " + writePos + " bytes, expected " + limit);
        }
        if (suffix > 0) {
            System.arraycopy(oldBytes, oldBytes.length - suffix, out, limit, suffix);
        }
        in.expectEnd();
        return out;
    }

    private static int suffixMatch(byte[] a, int firstLen, byte[] b, int secondLen, int prefix) {
        int max = Math.min(firstLen, secondLen) - prefix;
        int matched = 0;
        // Compares 8 bytes at a time, back from the end
        while (matched + 8 <= max) {
            long la = (long) LONGS.get(a, firstLen - matched - 8);
            long lb = (long) LONGS.get(b, secondLen - matched - 8);
            if (la != lb) {
                break;
            }
            matched += 8;
        }
        while (matched < max && a[firstLen - 1 - matched] == b[secondLen - 1 - matched]) {
            matched++;
        }
        return matched;
    }

    private static long rollHash(byte[] data, int offset) {
        long h = 0L;
        for (int i = 0; i < BLOCK; i++) {
            h = h * ROLL_BASE + (data[offset + i] & 0xFF);
        }
        return h;
    }

}
