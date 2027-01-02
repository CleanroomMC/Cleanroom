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

import com.google.common.base.Preconditions;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;

/**
 * Reads what {@link BytesWriter} writes, from a range of a byte array. Every read is bounds checked against the range,
 * so bytes from a peer or a damaged cache can't read past the range or ask for more memory than the range could hold.
 * <p>
 * A length, count or ordinal out of bounds throws {@link IndexOutOfBoundsException}, and any other malformed value
 * throws {@link IllegalArgumentException}. Whatever an {@link Unmarshaller} throws passes through.
 * <p>
 * List and map entries may take no bytes, so their counts draw from an entry budget of the range's length plus 65536,
 * which nested reads and {@link #section}s share.
 * <p>
 * Open for subclasses that decode their own layout in a hot loop. Every method is final.
 */
public class BytesReader {

    private final byte[] data;
    private final int end;
    private final long[] entryBudget;

    private int at;

    /**
     * Reads all of {@code data}.
     */
    public BytesReader(byte[] data) {
        this(data, 0, data.length);
    }

    /**
     * Reads {@code data} from {@code offset} to its end, without copying it.
     */
    public BytesReader(byte[] data, int offset) {
        this(data, offset, data.length - offset);
    }

    /**
     * Reads {@code length} bytes of {@code data} from {@code offset}, without copying them.
     */
    public BytesReader(byte[] data, int offset, int length) {
        this(data, offset, length, new long[] { length + 65536L });
    }

    private BytesReader(byte[] data, int offset, int length, long[] entryBudget) {
        Preconditions.checkPositionIndexes(offset, offset + length, data.length);
        this.data = data;
        this.at = offset;
        this.end = offset + length;
        this.entryBudget = entryBudget;
    }

    /**
     * 1 byte.
     */
    public final byte int8() {
        require(1);
        return data[at++];
    }

    /**
     * 1 byte, as 0 to 255.
     */
    public final int unsignedInt8() {
        return int8() & 0xFF;
    }

    /**
     * 2 bytes.
     */
    public final short int16() {
        require(2);
        short value = (short) BytesWriter.SHORT.get(data, at);
        at += 2;
        return value;
    }

    /**
     * 4 bytes.
     */
    public final int int32() {
        require(4);
        int value = (int) BytesWriter.INT.get(data, at);
        at += 4;
        return value;
    }

    /**
     * 8 bytes.
     */
    public final long int64() {
        require(8);
        long value = (long) BytesWriter.LONG.get(data, at);
        at += 8;
        return value;
    }

    /**
     * 4 bytes.
     */
    public final float float32() {
        return Float.intBitsToFloat(int32());
    }

    /**
     * 8 bytes.
     */
    public final double float64() {
        return Double.longBitsToDouble(int64());
    }

    /**
     * 1 to 5 bytes.
     */
    public final int varUnsignedInt() {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            byte next = int8();
            value |= (next & 0x7F) << shift;
            if (next >= 0) {
                if (shift == 28 && next > 0x0F) {
                    throw new IllegalArgumentException("A varint overflows an int at " + (at - 1));
                }
                return value;
            }
        }
        throw new IllegalArgumentException("A varint runs past 5 bytes at " + (at - 1));
    }

    /**
     * 1 to 5 bytes, zigzag.
     */
    public final int varSignedInt() {
        int value = varUnsignedInt();
        return value >>> 1 ^ -(value & 1);
    }

    /**
     * 1 to 10 bytes.
     */
    public final long varUnsignedLong() {
        long value = 0;
        for (int shift = 0; shift < 70; shift += 7) {
            byte next = int8();
            value |= (long) (next & 0x7F) << shift;
            if (next >= 0) {
                if (shift == 63 && next > 1) {
                    throw new IllegalArgumentException("A varint overflows a long at " + (at - 1));
                }
                return value;
            }
        }
        throw new IllegalArgumentException("A varint runs past 10 bytes at " + (at - 1));
    }

    /**
     * 1 to 10 bytes, zigzag.
     */
    public final long varSignedLong() {
        long value = varUnsignedLong();
        return value >>> 1 ^ -(value & 1);
    }

    /**
     * 1 byte, true unless 0.
     */
    public final boolean booleanValue() {
        return int8() != 0;
    }

    /**
     * Reads {@link BytesWriter#byteValue}.
     */
    public final byte byteValue() {
        return int8();
    }

    /**
     * Reads {@link BytesWriter#shortValue}.
     */
    public final short shortValue() {
        int value = varSignedInt();
        if (value != (short) value) {
            throw new IllegalArgumentException(value + " doesn't fit a short at " + at);
        }
        return (short) value;
    }

    /**
     * Reads {@link BytesWriter#charValue}.
     */
    public final char charValue() {
        int value = varUnsignedInt();
        if (value != (char) value) {
            throw new IllegalArgumentException(value + " doesn't fit a char at " + at);
        }
        return (char) value;
    }

    /**
     * Reads {@link BytesWriter#intValue}.
     */
    public final int intValue() {
        return varSignedInt();
    }

    /**
     * Reads {@link BytesWriter#longValue}.
     */
    public final long longValue() {
        return varSignedLong();
    }

    /**
     * Reads {@link BytesWriter#floatValue}.
     */
    public final float floatValue() {
        return float32();
    }

    /**
     * Reads {@link BytesWriter#doubleValue}.
     */
    public final double doubleValue() {
        return float64();
    }

    /**
     * 1 to 5 bytes, an ordinal of {@code type}.
     */
    public final <E extends Enum<E>> E constant(Class<E> type) {
        E[] constants = type.getEnumConstants();
        return constants[Preconditions.checkElementIndex(varUnsignedInt(), constants.length, type.getSimpleName())];
    }

    /**
     * Reads {@link BytesWriter#nullableConstant}.
     */
    public final <E extends Enum<E>> @Nullable E nullableConstant(Class<E> type) {
        E[] constants = type.getEnumConstants();
        int ordinal = varUnsignedInt() - 1;
        return ordinal == -1
                ? null
                : constants[Preconditions.checkElementIndex(ordinal, constants.length, type.getSimpleName())];
    }

    /**
     * Reads {@link BytesWriter#constants}.
     *
     * @return a new set
     */
    public final <E extends Enum<E>> EnumSet<E> constants(Class<E> type) {
        E[] constants = type.getEnumConstants();
        EnumSet<E> set = EnumSet.noneOf(type);
        int words = Preconditions.checkPositionIndex(varUnsignedInt(), constants.length + 63 >>> 6, "word count");
        for (int base = 0; base < words << 6; base += 64) {
            long word = varUnsignedLong();
            if (word != 0) {
                Preconditions.checkElementIndex(base + 63 - Long.numberOfLeadingZeros(word), constants.length,
                        type.getSimpleName());
            }
            for (; word != 0; word &= word - 1) {
                set.add(constants[base + Long.numberOfTrailingZeros(word)]);
            }
        }
        return set;
    }

    /**
     * Copies the next {@code length} bytes, which {@link BytesWriter#raw} wrote without a length.
     */
    public final byte[] raw(int length) {
        byte[] bytes = new byte[length(length, 1)];
        read(bytes, 0, length);
        return bytes;
    }

    /**
     * Copies the next {@code length} bytes into {@code into}.
     */
    public final void read(byte[] into, int offset, int length) {
        Preconditions.checkPositionIndexes(offset, offset + length, into.length);
        require(length);
        System.arraycopy(data, at, into, offset, length);
        at += length;
    }

    /**
     * As many bytes as {@code unmarshaller} reads.
     */
    public final <T> T read(Unmarshaller<? extends T> unmarshaller) {
        return unmarshaller.unmarshal(this);
    }

    /**
     * A {@link #varUnsignedInt} length, then that many bytes.
     */
    public final byte[] bytes() {
        return raw(varUnsignedInt());
    }

    /**
     * A {@link #varUnsignedInt} count, then 4 bytes per value.
     */
    public final int[] ints() {
        int[] values = new int[length(varUnsignedInt(), 4)];
        for (int i = 0; i < values.length; i++) {
            values[i] = (int) BytesWriter.INT.get(data, at);
            at += 4;
        }
        return values;
    }

    /**
     * A {@link #varUnsignedInt} count, then 8 bytes per value.
     */
    public final long[] longs() {
        long[] values = new long[length(varUnsignedInt(), 8)];
        for (int i = 0; i < values.length; i++) {
            values[i] = (long) BytesWriter.LONG.get(data, at);
            at += 8;
        }
        return values;
    }

    /**
     * A {@link #varUnsignedInt} count, then 8 values per byte from the lowest bit.
     */
    public final boolean[] booleans() {
        int count = varUnsignedInt();
        Preconditions.checkPositionIndex(count, (int) Math.min(remaining() * 8L, Integer.MAX_VALUE), "count");
        boolean[] values = new boolean[count];
        for (int i = 0; i < count; i++) {
            values[i] = (data[at + (i >>> 3)] >> (i & 7) & 1) != 0;
        }
        at += (int) (count + 7L >>> 3);
        return values;
    }

    /**
     * A {@link #varUnsignedInt} count, then 2 bytes per value.
     */
    public final short[] shorts() {
        short[] values = new short[length(varUnsignedInt(), 2)];
        for (int i = 0; i < values.length; i++) {
            values[i] = (short) BytesWriter.SHORT.get(data, at);
            at += 2;
        }
        return values;
    }

    /**
     * A {@link #varUnsignedInt} count, then 2 bytes per value.
     */
    public final char[] chars() {
        char[] values = new char[length(varUnsignedInt(), 2)];
        for (int i = 0; i < values.length; i++) {
            values[i] = (char) (short) BytesWriter.SHORT.get(data, at);
            at += 2;
        }
        return values;
    }

    /**
     * A {@link #varUnsignedInt} count, then 4 bytes per value.
     */
    public final float[] floats() {
        float[] values = new float[length(varUnsignedInt(), 4)];
        for (int i = 0; i < values.length; i++) {
            values[i] = Float.intBitsToFloat((int) BytesWriter.INT.get(data, at));
            at += 4;
        }
        return values;
    }

    /**
     * A {@link #varUnsignedInt} count, then 8 bytes per value.
     */
    public final double[] doubles() {
        double[] values = new double[length(varUnsignedInt(), 8)];
        for (int i = 0; i < values.length; i++) {
            values[i] = Double.longBitsToDouble((long) BytesWriter.LONG.get(data, at));
            at += 8;
        }
        return values;
    }

    /**
     * A {@link #varUnsignedInt} byte length, then UTF-8.
     */
    public final String text() {
        int length = length(varUnsignedInt(), 1);
        String text = new String(data, at, length, StandardCharsets.UTF_8);
        at += length;
        return text;
    }

    /**
     * A {@link #booleanValue} flag, then the value when there is one.
     */
    public final <T> @Nullable T nullable(Unmarshaller<? extends T> unmarshaller) {
        return booleanValue() ? read(unmarshaller) : null;
    }

    /**
     * Reads a {@link #varUnsignedInt} entry count and deducts it from the budget
     * shared by this reader and its {@link #section sections}.
     * <p>
     * Call once per container, before reading its entries.
     * Entries may take zero bytes, so check {@link #remaining()} separately before pre-allocating storage.
     *
     * @throws IndexOutOfBoundsException if the count exceeds {@link Integer#MAX_VALUE}
     * @throws IllegalArgumentException if the count exceeds the remaining entry budget
     */
    public final int entries() {
        int count = Preconditions.checkPositionIndex(varUnsignedInt(), Integer.MAX_VALUE, "count");
        if (count > entryBudget[0]) {
            throw new IllegalArgumentException(count + " entries at " + at + " exceed the " + entryBudget[0]
                            + " left to this read");
        }
        entryBudget[0] -= count;
        return count;
    }

    /**
     * A {@link #varUnsignedInt} count, then each value.
     *
     * @return an unmodifiable list
     */
    public final <T> List<T> list(Unmarshaller<? extends T> unmarshaller) {
        int count = entries();
        List<T> values = new ArrayList<>(Math.min(count, remaining()));
        for (int i = 0; i < count; i++) {
            values.add(unmarshaller.unmarshal(this));
        }
        return Collections.unmodifiableList(values);
    }

    /**
     * A {@link #varUnsignedInt} count, then each key followed by its value.
     *
     * @return an unmodifiable map in the written order
     */
    public final <K, V> Map<K, V> map(Unmarshaller<? extends K> keys, Unmarshaller<? extends V> values) {
        int count = entries();
        SequencedMap<K, V> map = LinkedHashMap.newLinkedHashMap(Math.min(count, remaining()));
        for (int i = 0; i < count; i++) {
            map.put(keys.unmarshal(this), values.unmarshal(this));
        }
        return Collections.unmodifiableSequencedMap(map);
    }

    /**
     * A reader over the next {@link BytesWriter#section}, a 4-byte length then its body, which this reader skips.
     */
    public final BytesReader section() {
        int length = length(int32(), 1);
        BytesReader section = new BytesReader(data, at, length, entryBudget);
        at += length;
        return section;
    }

    /**
     * The index into the backing array.
     */
    public final int position() {
        return at;
    }

    /**
     * The number of bytes left in the range.
     */
    public final int remaining() {
        return end - at;
    }

    /**
     * Whether any bytes are left in the range.
     */
    public final boolean hasRemaining() {
        return at < end;
    }

    /**
     * @throws IllegalArgumentException when bytes are left over, which means the reader and writer disagree on the layout
     */
    public final void expectEnd() {
        if (at != end) {
            throw new IllegalArgumentException(remaining() + " bytes are left over");
        }
    }

    private void require(int length) {
        Preconditions.checkPositionIndex(length, end - at, "length");
    }

    /**
     * Checks a count of elements of {@code width} bytes against what is left before anything is allocated.
     */
    private int length(int count, int width) {
        return Preconditions.checkPositionIndex(count, (end - at) / width, "count");
    }

}
