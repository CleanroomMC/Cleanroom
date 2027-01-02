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

import com.cleanroommc.cleanroom.marshal.Marshaller;

import com.google.common.base.Preconditions;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * A growable byte array that {@link BytesReader} reads back. Fixed-width numbers are little-endian. Lengths and counts
 * are unsigned varints. Outgrowing the largest array throws {@link IllegalArgumentException}. Whatever a
 * {@link Marshaller} throws passes through.
 */
public final class BytesWriter {

    static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private static final int MAX_SIZE = Integer.MAX_VALUE - 8;

    private byte[] bytes;
    private int size;

    public BytesWriter() {
        this(64);
    }

    public BytesWriter(int capacity) {
        bytes = new byte[Math.max(capacity, 16)];
    }

    /**
     * 1 byte, the low 8 bits of {@code value}.
     */
    public BytesWriter int8(int value) {
        ensure(1);
        bytes[size++] = (byte) value;
        return this;
    }

    /**
     * 2 bytes, the low 16 bits of {@code value}.
     */
    public BytesWriter int16(int value) {
        ensure(2);
        SHORT.set(bytes, size, (short) value);
        size += 2;
        return this;
    }

    /**
     * 4 bytes.
     */
    public BytesWriter int32(int value) {
        ensure(4);
        INT.set(bytes, size, value);
        size += 4;
        return this;
    }

    /**
     * 8 bytes.
     */
    public BytesWriter int64(long value) {
        ensure(8);
        LONG.set(bytes, size, value);
        size += 8;
        return this;
    }

    /**
     * 4 bytes, the IEEE 754 bits.
     */
    public BytesWriter float32(float value) {
        return int32(Float.floatToRawIntBits(value));
    }

    /**
     * 8 bytes, the IEEE 754 bits.
     */
    public BytesWriter float64(double value) {
        return int64(Double.doubleToRawLongBits(value));
    }

    /**
     * 1 to 5 bytes, 7 bits per byte, so values under 128 take 1. A negative value takes all 5, so use
     * {@link #varSignedInt} where it can be negative.
     */
    public BytesWriter varUnsignedInt(int value) {
        ensure(5);
        while ((value & ~0x7F) != 0) {
            bytes[size++] = (byte) (value & 0x7F | 0x80);
            value >>>= 7;
        }
        bytes[size++] = (byte) value;
        return this;
    }

    /**
     * 1 to 5 bytes. Zigzag maps small values of either sign to short varints, so -1 and 1 take 1 byte.
     */
    public BytesWriter varSignedInt(int value) {
        return varUnsignedInt(value << 1 ^ value >> 31);
    }

    /**
     * 1 to 10 bytes, 7 bits per byte. A negative value takes all 10.
     */
    public BytesWriter varUnsignedLong(long value) {
        ensure(10);
        while ((value & ~0x7FL) != 0) {
            bytes[size++] = (byte) (value & 0x7F | 0x80);
            value >>>= 7;
        }
        bytes[size++] = (byte) value;
        return this;
    }

    /**
     * 1 to 10 bytes, zigzag like {@link #varSignedInt}.
     */
    public BytesWriter varSignedLong(long value) {
        return varUnsignedLong(value << 1 ^ value >> 63);
    }

    /**
     * The ordinal as a {@link #varUnsignedInt}, 1 byte for the first 128 constants. Reordering the constants changes
     * what earlier bytes read back as.
     */
    public <E extends Enum<E>> BytesWriter constant(E value) {
        return varUnsignedInt(value.ordinal());
    }

    /**
     * As {@link #constant}, with the ordinal shifted up by 1 so 0 stands for null.
     */
    public <E extends Enum<E>> BytesWriter nullableConstant(@Nullable E value) {
        return varUnsignedInt(value == null ? 0 : value.ordinal() + 1);
    }

    /**
     * A bit per constant of {@code type}, set for each one in {@code values}, as a {@link #varUnsignedInt} count of
     * 64-constant words up to the highest one set, then each word as a {@link #varUnsignedLong}. Appending constants
     * keeps the bytes readable. 2 bytes hold any set of an enum with up to 7 constants.
     */
    public <E extends Enum<E>> BytesWriter constants(Set<E> values, Class<E> type) {
        long[] words = new long[type.getEnumConstants().length + 63 >>> 6];
        int count = 0;
        for (E value : values) {
            int word = value.ordinal() >>> 6;
            words[word] |= 1L << value.ordinal();
            count = Math.max(count, word + 1);
        }
        varUnsignedInt(count);
        for (int i = 0; i < count; i++) {
            varUnsignedLong(words[i]);
        }
        return this;
    }

    /**
     * {@code from.length} bytes without a length, for a reader that knows how many to take.
     */
    public BytesWriter raw(byte[] from) {
        return raw(from, 0, from.length);
    }

    /**
     * {@code length} bytes of {@code from} without a length.
     */
    public BytesWriter raw(byte[] from, int offset, int length) {
        Preconditions.checkPositionIndexes(offset, offset + length, from.length);
        ensure(length);
        System.arraycopy(from, offset, bytes, size, length);
        size += length;
        return this;
    }

    /**
     * A {@link #varUnsignedInt} length, then the bytes.
     */
    public BytesWriter bytes(byte[] value) {
        return varUnsignedInt(value.length).raw(value);
    }

    /**
     * A {@link #varUnsignedInt} count, then 4 bytes per value.
     */
    public BytesWriter ints(int[] values) {
        varUnsignedInt(values.length);
        ensure(values.length * 4L);
        for (int value : values) {
            INT.set(bytes, size, value);
            size += 4;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then 8 bytes per value.
     */
    public BytesWriter longs(long[] values) {
        varUnsignedInt(values.length);
        ensure(values.length * 8L);
        for (long value : values) {
            LONG.set(bytes, size, value);
            size += 8;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then 8 values per byte from the lowest bit, the last byte padded with 0s.
     */
    public BytesWriter booleans(boolean[] values) {
        varUnsignedInt(values.length);
        ensure(values.length + 7L >>> 3);
        for (int i = 0; i < values.length; i += 8) {
            int packed = 0;
            for (int bit = 0, bits = Math.min(8, values.length - i); bit < bits; bit++) {
                packed |= (values[i + bit] ? 1 : 0) << bit;
            }
            bytes[size++] = (byte) packed;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then 2 bytes per value.
     */
    public BytesWriter shorts(short[] values) {
        varUnsignedInt(values.length);
        ensure(values.length * 2L);
        for (short value : values) {
            SHORT.set(bytes, size, value);
            size += 2;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then 2 bytes per value.
     */
    public BytesWriter chars(char[] values) {
        varUnsignedInt(values.length);
        ensure(values.length * 2L);
        for (char value : values) {
            SHORT.set(bytes, size, (short) value);
            size += 2;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then 4 bytes per value, the IEEE 754 bits.
     */
    public BytesWriter floats(float[] values) {
        varUnsignedInt(values.length);
        ensure(values.length * 4L);
        for (float value : values) {
            INT.set(bytes, size, Float.floatToRawIntBits(value));
            size += 4;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then 8 bytes per value, the IEEE 754 bits.
     */
    public BytesWriter doubles(double[] values) {
        varUnsignedInt(values.length);
        ensure(values.length * 8L);
        for (double value : values) {
            LONG.set(bytes, size, Double.doubleToRawLongBits(value));
            size += 8;
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} byte length, then the UTF-8 bytes.
     */
    public BytesWriter text(String value) {
        int len = value.length();
        boolean ascii = true;
        for (int i = 0; i < len; i++) {
            if (value.charAt(i) >= 0x80) {
                ascii = false;
                break;
            }
        }
        if (!ascii) {
            return bytes(value.getBytes(StandardCharsets.UTF_8));
        }
        varUnsignedInt(len);
        ensure(len);
        for (int i = 0; i < len; i++) {
            bytes[size++] = (byte) value.charAt(i);
        }
        return this;
    }

    /**
     * As many bytes as {@code marshaller} writes.
     */
    public <T> BytesWriter write(T value, Marshaller<? super T> marshaller) {
        marshaller.marshal(this, value);
        return this;
    }

    /**
     * 1 byte, 0 or 1.
     */
    public BytesWriter booleanValue(boolean value) {
        return int8(value ? 1 : 0);
    }

    /**
     * As {@link #int8}, 1 byte.
     */
    public BytesWriter byteValue(byte value) {
        return int8(value);
    }

    /**
     * As {@link #varSignedInt}, 1 to 3 bytes.
     */
    public BytesWriter shortValue(short value) {
        return varSignedInt(value);
    }

    /**
     * As {@link #varUnsignedInt}, 1 to 3 bytes.
     */
    public BytesWriter charValue(char value) {
        return varUnsignedInt(value);
    }

    /**
     * As {@link #varSignedInt}, 1 to 5 bytes.
     */
    public BytesWriter intValue(int value) {
        return varSignedInt(value);
    }

    /**
     * As {@link #varSignedLong}, 1 to 10 bytes.
     */
    public BytesWriter longValue(long value) {
        return varSignedLong(value);
    }

    /**
     * As {@link #float32}, 4 bytes.
     */
    public BytesWriter floatValue(float value) {
        return float32(value);
    }

    /**
     * As {@link #float64}, 8 bytes.
     */
    public BytesWriter doubleValue(double value) {
        return float64(value);
    }

    /**
     * A {@link #booleanValue} flag, then the value when there is one.
     */
    public <T> BytesWriter nullable(@Nullable T value, Marshaller<? super T> marshaller) {
        booleanValue(value != null);
        return value != null ? write(value, marshaller) : this;
    }

    /**
     * A {@link #varUnsignedInt} count, then each value.
     */
    public <T> BytesWriter list(Collection<? extends T> values, Marshaller<? super T> marshaller) {
        varUnsignedInt(values.size());
        for (T value : values) {
            marshaller.marshal(this, value);
        }
        return this;
    }

    /**
     * A {@link #varUnsignedInt} count, then each key followed by its value.
     */
    public <K, V> BytesWriter map(Map<? extends K, ? extends V> map, Marshaller<? super K> keys,
            Marshaller<? super V> values) {
        varUnsignedInt(map.size());
        for (Map.Entry<? extends K, ? extends V> entry : map.entrySet()) {
            keys.marshal(this, entry.getKey());
            values.marshal(this, entry.getValue());
        }
        return this;
    }

    /**
     * Writes {@code body} behind its length as a 4-byte {@link #int32}, so {@link BytesReader#section} can skip or
     * slice it without decoding it.
     */
    public BytesWriter section(Consumer<BytesWriter> body) {
        ensure(4);
        int at = size;
        size += 4;
        body.accept(this);
        INT.set(bytes, at, size - at - 4);
        return this;
    }

    /**
     * Everything {@code other} wrote, without a length.
     */
    public BytesWriter append(BytesWriter other) {
        return raw(other.bytes, 0, other.size);
    }

    /**
     * The number of bytes written.
     */
    public int size() {
        return size;
    }

    /**
     * Drops the written bytes and keeps the array for reuse.
     */
    public BytesWriter reset() {
        size = 0;
        return this;
    }

    /**
     * A copy of the written bytes.
     */
    public byte[] toArray() {
        return Arrays.copyOf(bytes, size);
    }

    /**
     * Copies both writers in order without modifying either one.
     *
     * @param suffix the writer whose bytes follow this writer's bytes
     */
    public byte[] toArray(BytesWriter suffix) {
        if (suffix.size > MAX_SIZE - size) {
            throw new IllegalArgumentException(suffix.size + " more bytes after " + size + " exceed the " + MAX_SIZE
                            + " limit");
        }
        byte[] result = new byte[size + suffix.size];
        System.arraycopy(bytes, 0, result, 0, size);
        System.arraycopy(suffix.bytes, 0, result, size, suffix.size);
        return result;
    }

    /**
     * The written bytes without a copy, valid until the next write or {@link #reset}.
     */
    public ByteBuffer view() {
        return ByteBuffer.wrap(bytes, 0, size).asReadOnlyBuffer();
    }

    private void ensure(long more) {
        if (more > bytes.length - size) {
            long needed = size + more;
            if (needed > MAX_SIZE) {
                throw new IllegalArgumentException(more + " more bytes after " + size + " exceed the " + MAX_SIZE
                                + " limit");
            }
            bytes = Arrays.copyOf(bytes, (int) Math.clamp(bytes.length * 2L, needed, MAX_SIZE));
        }
    }

}
