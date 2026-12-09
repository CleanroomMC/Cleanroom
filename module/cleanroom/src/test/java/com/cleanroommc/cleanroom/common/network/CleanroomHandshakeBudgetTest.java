/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.network;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CleanroomHandshakeBudgetTest {

    private static int written(CleanroomHandshake handshake) {
        ByteBuf buffer = Unpooled.buffer();
        try {
            handshake.write(buffer);
            return buffer.readableBytes();
        } finally {
            buffer.release();
        }
    }

    private static Map<String, CleanroomHandshake.Reads> reads(int count) {
        Map<String, CleanroomHandshake.Reads> reads = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            reads.put("data/category" + i, new CleanroomHandshake.Reads(1, 200));
        }
        return reads;
    }

    private static Map<String, byte[]> digests(int count) {
        Map<String, byte[]> digests = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            digests.put("data/category" + i, new byte[32]);
        }
        return digests;
    }

    @Test
    void everyBudgetHoldsFromTheEmptyHandshakeUp() {
        Map<String, CleanroomHandshake.Reads> reads = reads(4);
        Map<String, byte[]> digests = digests(4);
        int full = written(CleanroomHandshake.local(reads, digests, Integer.MAX_VALUE));
        // The protocol, flags byte, and two empty counts
        for (int budget = 4; budget <= full; budget++) {
            assertThat(written(CleanroomHandshake.local(reads, digests, budget))).isLessThanOrEqualTo(budget);
        }
        CleanroomHandshake empty = CleanroomHandshake.local(reads, digests, 4);
        assertThat(empty.reads()).isEmpty();
        assertThat(empty.readsComplete()).isFalse();
        assertThat(empty.digests()).isEmpty();
    }

    @Test
    void oversizedReadsAreCutToTheBudget() {
        Map<String, CleanroomHandshake.Reads> reads = reads(300);
        int budget = 1000;
        CleanroomHandshake fitted = CleanroomHandshake.local(reads, digests(300), budget);
        assertThat(written(fitted)).isLessThanOrEqualTo(budget);
        assertThat(fitted.reads()).isNotEmpty().hasSizeLessThan(300);
        assertThat(fitted.digests()).isEmpty();
        // 128 ranges take a two-byte count
        int counts = written(CleanroomHandshake.local(reads(128), Map.of(), Integer.MAX_VALUE));
        assertThat(written(CleanroomHandshake.local(reads(128), Map.of(), counts - 1))).isLessThanOrEqualTo(counts - 1);
    }

}
