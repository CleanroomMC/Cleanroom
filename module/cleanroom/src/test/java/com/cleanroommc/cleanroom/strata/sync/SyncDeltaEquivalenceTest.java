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

import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

/**
 * Equivalence and malformed input tests for {@link BinaryPatch} and columnar {@link SyncSchema}.
 */
class SyncDeltaEquivalenceTest {

    private static byte[] noise() {
        byte[] bytes = new byte[16_384];
        new Random(7).nextBytes(bytes);
        return bytes;
    }

    private static byte[] edited(byte[] base) {
        byte[] edited = base.clone();
        edited[4096] ^= 0x5A;
        edited[4097] = 12;
        return edited;
    }

    private static Stream<Arguments> rewrites() {
        byte[] base = noise();
        byte[] moved = new byte[base.length + 512];
        System.arraycopy(base, 0, moved, 0, 2000);
        Arrays.fill(moved, 2000, 2200, (byte) 0x33);
        System.arraycopy(base, 4000, moved, 2200, 4000);
        System.arraycopy(base, 2000, moved, 6200, 2000);
        System.arraycopy(base, 8000, moved, 8200, base.length - 8000);
        byte[] small = "hello world".getBytes(StandardCharsets.UTF_8);
        return Stream.of(argumentSet("no change", base, base), argumentSet("moved and inserted blocks", base, moved),
                argumentSet("less than a block", small, "hello strata!".getBytes(StandardCharsets.UTF_8)), argumentSet(
                        "an empty target", small, new byte[0]));
    }

    private static Stream<Arguments> brokenPatches() {
        byte[] base = noise();
        byte[] patch = BinaryPatch.diff(base, edited(base));
        byte[] opcode = new BytesWriter()
                .varUnsignedInt(1)
                .varUnsignedInt(0)
                .varUnsignedInt(0)
                .varUnsignedInt(1)
                .int8(99)
                .toArray();
        byte[] copy = new BytesWriter()
                .varUnsignedInt(10)
                .varUnsignedInt(0)
                .varUnsignedInt(0)
                .varUnsignedInt(1)
                .int8(0)
                .varUnsignedInt(base.length)
                .varUnsignedInt(5)
                .toArray();
        byte[] prefix = new BytesWriter()
                .varUnsignedInt(4)
                .varUnsignedInt(10)
                .varUnsignedInt(0)
                .varUnsignedInt(0)
                .toArray();
        return Stream.of(argumentSet("a target over the limit", base, patch, base.length - 1), argumentSet(
                        "an unknown opcode", base, opcode, 16),
                argumentSet("a copy past the base", base, copy, 16), argumentSet("a cut end", base, Arrays.copyOf(patch,
                                patch.length - 1),
                        32_768),
                argumentSet("a prefix longer than the target", "hello world".getBytes(StandardCharsets.UTF_8), prefix,
                        16));
    }

    @ParameterizedTest
    @MethodSource("rewrites")
    void aBinaryPatchRebuildsTheTarget(byte[] base, byte[] target) {
        assertThat(BinaryPatch.apply(base, BinaryPatch.diff(base, target), target.length)).isEqualTo(target);
    }

    @Test
    void aSmallEditMakesASmallBinaryPatch() {
        byte[] base = noise();
        byte[] target = edited(base);
        byte[] patch = BinaryPatch.diff(base, target);
        assertThat(patch).hasSizeLessThan(128);
        assertThat(BinaryPatch.apply(base, patch, target.length)).isEqualTo(target);
    }

    @ParameterizedTest
    @MethodSource("brokenPatches")
    void aBrokenBinaryPatchIsRefused(byte[] base, byte[] patch, int limit) {
        assertThatIllegalArgumentException().isThrownBy(() -> BinaryPatch.apply(base, patch, limit));
    }

    @Test
    void columnarKeyedSchemaRejectsMalformedPayloads() {
        SyncSchema<Obj2ObjOrderedMap<Namespaced, String>> schema = SyncSchema.version(1, Marshals.TEXT)
                .keyed(map -> map, map -> map);
        // Duplicate key
        byte[] dup = new BytesWriter()
                .intValue(1)
                .varUnsignedInt(2)
                .varUnsignedInt(1)
                .text("ns")
                .varUnsignedInt(0)
                .varUnsignedInt(0)
                .text("a")
                .text("a")
                .varUnsignedInt(2)
                .varUnsignedInt(2)
                .varUnsignedInt(4)
                .int8(1)
                .int8('x')
                .int8(1)
                .int8('y')
                .toArray();
        assertThatIllegalArgumentException()
                .isThrownBy(() -> schema.decode(dup))
                .withMessageContaining("Duplicate keyed entry id");

        // Blob length mismatch
        byte[] mismatch = new BytesWriter()
                .intValue(1)
                .varUnsignedInt(1)
                .varUnsignedInt(1)
                .text("ns")
                .varUnsignedInt(0)
                .text("a")
                .varUnsignedInt(2)
                .varUnsignedInt(3)
                .int8(1)
                .int8('x')
                .int8(0)
                .toArray();
        assertThatIllegalArgumentException().isThrownBy(() -> schema.decode(mismatch));

        // Truncated
        byte[] encoded = schema.encode(Obj2ObjOrderedMap.of(new Identifier("ns", "a"), "x"));
        byte[] truncated = Arrays.copyOf(encoded, encoded.length - 1);
        assertThatIllegalArgumentException().isThrownBy(() -> schema.decode(truncated));
    }

}
