/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import com.cleanroommc.cleanroom.marshal.Unmarshaller;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BytesTest {

    private static String hex(BytesWriter out) {
        return HexFormat.of().formatHex(out.toArray());
    }

    @Test
    void fixedWidthNumbersAreLittleEndian() {
        assertThat(hex(new BytesWriter().int16(0x0102))).isEqualTo("0201");
        assertThat(hex(new BytesWriter().int32(0x01020304))).isEqualTo("04030201");
        assertThat(hex(new BytesWriter().int64(0x0102030405060708L))).isEqualTo("0807060504030201");
        assertThat(hex(new BytesWriter().float32(1.0F))).isEqualTo("0000803f");
    }

    @Test
    void varintsAreShortForSmallValues() {
        assertThat(hex(new BytesWriter().varUnsignedInt(0))).isEqualTo("00");
        assertThat(hex(new BytesWriter().varUnsignedInt(127))).isEqualTo("7f");
        assertThat(hex(new BytesWriter().varUnsignedInt(300))).isEqualTo("ac02");
        assertThat(hex(new BytesWriter().varUnsignedInt(-1))).isEqualTo("ffffffff0f");
        assertThat(hex(new BytesWriter().varSignedInt(-1))).isEqualTo("01");
        assertThat(hex(new BytesWriter().varSignedInt(1))).isEqualTo("02");
        assertThat(hex(new BytesWriter().varSignedLong(-1))).isEqualTo("01");
        assertThat(hex(new BytesWriter().text("hi"))).isEqualTo("026869");
    }

    @Test
    void everyPrimitiveRoundTrips() {
        int[] ints = { 0, -1, Integer.MIN_VALUE, Integer.MAX_VALUE };
        long[] longs = { 0, -1, Long.MIN_VALUE, Long.MAX_VALUE };
        boolean[] booleans = { true, false, false, true, true, false, true, false, false, true };
        byte[] bytes = new BytesWriter()
                .booleanValue(true)
                .int8(-5)
                .int16(-2)
                .int32(Integer.MIN_VALUE)
                .int64(Long.MIN_VALUE)
                .float32(1.5F)
                .float64(-2.25)
                .varUnsignedInt(Integer.MAX_VALUE)
                .varSignedInt(Integer.MIN_VALUE)
                .varUnsignedLong(-1)
                .varSignedLong(Long.MIN_VALUE)
                .ints(ints)
                .longs(longs)
                .booleans(booleans)
                .shorts(new short[] { Short.MIN_VALUE, -1 })
                .chars(new char[] { 'a', Character.MAX_VALUE })
                .floats(new float[] { Float.NaN, -0.0F })
                .doubles(new double[] { Double.MAX_VALUE, Math.PI })
                .bytes(new byte[] { 9, 8 })
                .text("ünïcode 😀")
                .raw(new byte[] { 7 })
                .toArray();

        BytesReader in = new BytesReader(bytes);

        assertThat(in.booleanValue()).isTrue();
        assertThat(in.int8()).isEqualTo((byte) -5);
        assertThat(in.int16()).isEqualTo((short) -2);
        assertThat(in.int32()).isEqualTo(Integer.MIN_VALUE);
        assertThat(in.int64()).isEqualTo(Long.MIN_VALUE);
        assertThat(in.float32()).isEqualTo(1.5F);
        assertThat(in.float64()).isEqualTo(-2.25);
        assertThat(in.varUnsignedInt()).isEqualTo(Integer.MAX_VALUE);
        assertThat(in.varSignedInt()).isEqualTo(Integer.MIN_VALUE);
        assertThat(in.varUnsignedLong()).isEqualTo(-1);
        assertThat(in.varSignedLong()).isEqualTo(Long.MIN_VALUE);
        assertThat(in.ints()).isEqualTo(ints);
        assertThat(in.longs()).isEqualTo(longs);
        assertThat(in.booleans()).isEqualTo(booleans);
        assertThat(in.shorts()).containsExactly(Short.MIN_VALUE, (short) -1);
        assertThat(in.chars()).containsExactly('a', Character.MAX_VALUE);
        assertThat(in.floats()).containsExactly(Float.NaN, -0.0F);
        assertThat(in.doubles()).containsExactly(Double.MAX_VALUE, Math.PI);
        assertThat(in.bytes()).containsExactly(9, 8);
        assertThat(in.text()).isEqualTo("ünïcode 😀");
        assertThat(in.raw(1)).containsExactly(7);
        in.expectEnd();
    }

    @Test
    void javaTypesPickTheirFormat() {
        assertThat(hex(new BytesWriter().booleanValue(true))).isEqualTo("01");
        assertThat(hex(new BytesWriter().byteValue((byte) -1))).isEqualTo("ff");
        assertThat(hex(new BytesWriter().shortValue((short) -1))).isEqualTo("01");
        assertThat(hex(new BytesWriter().charValue('a'))).isEqualTo("61");
        assertThat(hex(new BytesWriter().intValue(-1))).isEqualTo("01");
        assertThat(hex(new BytesWriter().longValue(-1L))).isEqualTo("01");
        assertThat(hex(new BytesWriter().booleans(new boolean[] {
                        true, false, true, false, false, false, false, false, true
                }))).isEqualTo("090501");
    }

    @Test
    void sectionsCanBeSkippedOrSliced() {
        byte[] bytes = new BytesWriter()
                .section(body -> body.text("skipped").varUnsignedInt(1))
                .section(body -> body.text("read"))
                .varUnsignedInt(42)
                .toArray();

        BytesReader in = new BytesReader(bytes);
        in.section();
        BytesReader second = in.section();

        assertThat(second.text()).isEqualTo("read");
        second.expectEnd();
        assertThat(in.varUnsignedInt()).isEqualTo(42);
        in.expectEnd();
    }

    @Test
    void malformedBytesThrowBeforeAllocating() {
        byte[] hugeLength = new BytesWriter().varUnsignedInt(Integer.MAX_VALUE).toArray();
        byte[] longVarint = new byte[6];
        Arrays.fill(longVarint, (byte) 0x80);
        byte[] badOrdinal = new BytesWriter().varUnsignedInt(3).toArray();

        assertThatThrownBy(() -> new BytesReader(hugeLength).bytes()).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> new BytesReader(hugeLength).ints()).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> new BytesReader(hugeLength).booleans()).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> new BytesReader(longVarint).varUnsignedInt()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BytesReader(badOrdinal).constant(Color.class)).isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    void varintsRefuseBitsPastTheirWidth() {
        byte[] intMax = HexFormat.of().parseHex("ffffffff0f");
        byte[] intOver = HexFormat.of().parseHex("ffffffff1f");
        byte[] longMax = HexFormat.of().parseHex("ffffffffffffffffff01");
        byte[] longOver = HexFormat.of().parseHex("ffffffffffffffffff02");

        assertThat(new BytesReader(intMax).varUnsignedInt()).isEqualTo(-1);
        assertThat(new BytesReader(longMax).varUnsignedLong()).isEqualTo(-1);
        assertThatThrownBy(() -> new BytesReader(intOver).varUnsignedInt()).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BytesReader(longOver).varUnsignedLong()).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void constantsWriteOnlyTheWordsTheyUse() {
        assertThat(hex(new BytesWriter().constants(EnumSet.noneOf(Color.class), Color.class))).isEqualTo("00");
        assertThat(hex(new BytesWriter().constants(EnumSet.of(Color.BLUE), Color.class))).isEqualTo("0104");
        assertThat(new BytesReader(HexFormat.of().parseHex("0104")).constants(Color.class)).containsExactly(Color.BLUE);
        assertThatThrownBy(() -> new BytesReader(HexFormat.of()
                        .parseHex("020100")).constants(Color.class)).isInstanceOf(IndexOutOfBoundsException.class);
        assertThatThrownBy(() -> new BytesReader(HexFormat.of()
                        .parseHex("0108")).constants(Color.class)).isInstanceOf(IndexOutOfBoundsException.class);
    }

    @Test
    void sectionsShareTheEntryBudget() {
        int[] reads = { 0 };
        Unmarshaller<Object> nothing = _ -> {
            reads[0]++;
            return null;
        };
        byte[] bytes = new BytesWriter()
                .section(body -> body.varUnsignedInt(40_000))
                .section(body -> body.varUnsignedInt(40_000))
                .toArray();
        BytesReader alone = new BytesReader(bytes);
        alone.section();
        assertThat(alone.section().list(nothing)).hasSize(40_000);
        reads[0] = 0;

        BytesReader in = new BytesReader(bytes);
        assertThat(in.section().list(nothing)).hasSize(40_000);
        BytesReader second = in.section();

        assertThatThrownBy(() -> second.list(nothing)).isInstanceOf(IllegalArgumentException.class);
        assertThat(reads[0]).isEqualTo(40_000);
    }

    private enum Color {

        RED,
        GREEN,
        BLUE

    }

}
