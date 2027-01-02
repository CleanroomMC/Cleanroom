/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.util.BytesReader;

import java.io.ByteArrayOutputStream;

/**
 * Decodes COPY/INSERT binary deltas produced by CleanroomGradle's {@code GenerateBinPatches} task.
 */
final class BinDelta {

    private static final int COPY = 0;
    private static final int INSERT = 1;

    private BinDelta() { }

    static byte[] decode(byte[] original, byte[] delta) {
        BytesReader input = new BytesReader(delta);
        ByteArrayOutputStream output = new ByteArrayOutputStream(original.length + 64);
        while (input.remaining() > 0) {
            int tag = input.int8();
            switch (tag) {
                case COPY -> output.write(original, input.varUnsignedInt(), input.varUnsignedInt());
                case INSERT -> output.writeBytes(input.bytes());
                default -> throw new IllegalArgumentException("Corrupt delta: Unknown operation tag " + tag);
            }
        }
        return output.toByteArray();
    }

}
