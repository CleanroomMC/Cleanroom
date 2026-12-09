/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.marshal;

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.BitSet;
import java.util.UUID;

import static com.cleanroommc.cleanroom.marshal.Derivation.register;

/**
 * Built-in marshals for single values. Use {@link MarshalRegistry#register(Class, Marshal)} to register a custom marshal.
 * <p>
 * Primitives use the {@link BytesWriter} method named after their type, such as {@link BytesWriter#intValue}.
 */
public final class Marshals {

    public static final Marshal<Boolean> BOOL = Marshal.of(BytesWriter::booleanValue, BytesReader::booleanValue);
    public static final Marshal<Byte> BYTE = Marshal.of(BytesWriter::byteValue, BytesReader::byteValue);
    public static final Marshal<Short> SHORT = Marshal.of(BytesWriter::shortValue, BytesReader::shortValue);
    public static final Marshal<Character> CHAR = Marshal.of(BytesWriter::charValue, BytesReader::charValue);
    public static final Marshal<Integer> INT = Marshal.of(BytesWriter::intValue, BytesReader::intValue);
    public static final Marshal<Long> LONG = Marshal.of(BytesWriter::longValue, BytesReader::longValue);
    public static final Marshal<Float> FLOAT = Marshal.of(BytesWriter::floatValue, BytesReader::floatValue);
    public static final Marshal<Double> DOUBLE = Marshal.of(BytesWriter::doubleValue, BytesReader::doubleValue);
    public static final Marshal<String> TEXT = Marshal.of(BytesWriter::text, BytesReader::text);
    public static final Marshal<byte[]> BYTES = Marshal.of(BytesWriter::bytes, BytesReader::bytes);
    public static final Marshal<int[]> INTS = Marshal.of(BytesWriter::ints, BytesReader::ints);
    public static final Marshal<long[]> LONGS = Marshal.of(BytesWriter::longs, BytesReader::longs);
    public static final Marshal<boolean[]> BOOLS = Marshal.of(BytesWriter::booleans, BytesReader::booleans);
    public static final Marshal<short[]> SHORTS = Marshal.of(BytesWriter::shorts, BytesReader::shorts);
    public static final Marshal<char[]> CHARS = Marshal.of(BytesWriter::chars, BytesReader::chars);
    public static final Marshal<float[]> FLOATS = Marshal.of(BytesWriter::floats, BytesReader::floats);
    public static final Marshal<double[]> DOUBLES = Marshal.of(BytesWriter::doubles, BytesReader::doubles);
    public static final Marshal<UUID> UUID = Marshal.of((out, uuid) -> out.int64(uuid.getMostSignificantBits())
                    .int64(uuid.getLeastSignificantBits()),
            in -> new UUID(in.int64(), in.int64()));
    public static final Marshal<Instant> INSTANT = Marshal.of((out,
                    instant) -> out.varSignedLong(instant.getEpochSecond()).varUnsignedInt(instant.getNano()),
            in -> Instant.ofEpochSecond(in.varSignedLong(), in.varUnsignedInt()));
    public static final Marshal<Duration> DURATION = Marshal.of((out,
                    duration) -> out.varSignedLong(duration.getSeconds()).varUnsignedInt(duration.getNano()),
            in -> Duration.ofSeconds(in.varSignedLong(), in.varUnsignedInt()));
    public static final Marshal<BitSet> BIT_SET = LONGS.xmap(BitSet::valueOf, BitSet::toLongArray);
    public static final Marshal<BigInteger> BIG_INTEGER = BYTES.xmap(BigInteger::new, BigInteger::toByteArray);
    public static final Marshal<BigDecimal> BIG_DECIMAL = Marshal.of((out, decimal) -> out.bytes(decimal.unscaledValue()
                            .toByteArray())
                    .varSignedInt(decimal.scale()),
            in -> new BigDecimal(new BigInteger(in.bytes()), in.varSignedInt()));
    public static final Marshal<URI> URI = TEXT.xmap(java.net.URI::create, java.net.URI::toString);
    public static final Marshal<Path> PATH = TEXT.xmap(Path::of, Path::toString);
    public static final Marshal<JsonElement> JSON = TEXT.xmap(JsonParser::parseString, JsonElement::toString);
    public static final Marshal<JsonObject> JSON_OBJECT = JSON.xmap(JsonElement::getAsJsonObject, json -> json);
    public static final Marshal<JsonArray> JSON_ARRAY = JSON.xmap(JsonElement::getAsJsonArray, json -> json);
    public static final Marshal<JsonPrimitive> JSON_PRIMITIVE = JSON.xmap(JsonElement::getAsJsonPrimitive,
            json -> json);

    static {
        registerPrimitive(boolean.class, Boolean.class, BOOL);
        registerPrimitive(byte.class, Byte.class, BYTE);
        registerPrimitive(short.class, Short.class, SHORT);
        registerPrimitive(char.class, Character.class, CHAR);
        registerPrimitive(int.class, Integer.class, INT);
        registerPrimitive(long.class, Long.class, LONG);
        registerPrimitive(float.class, Float.class, FLOAT);
        registerPrimitive(double.class, Double.class, DOUBLE);
        register(String.class, TEXT);
        register(byte[].class, BYTES);
        register(int[].class, INTS);
        register(long[].class, LONGS);
        register(boolean[].class, BOOLS);
        register(short[].class, SHORTS);
        register(char[].class, CHARS);
        register(float[].class, FLOATS);
        register(double[].class, DOUBLES);
        register(UUID.class, UUID);
        register(Instant.class, INSTANT);
        register(Duration.class, DURATION);
        register(BitSet.class, BIT_SET);
        register(BigInteger.class, BIG_INTEGER);
        register(BigDecimal.class, BIG_DECIMAL);
        register(java.net.URI.class, URI);
        register(Path.class, PATH);
        register(JsonElement.class, JSON);
        register(JsonObject.class, JSON_OBJECT);
        register(JsonArray.class, JSON_ARRAY);
        register(JsonPrimitive.class, JSON_PRIMITIVE);
    }

    public static final MarshalRegistry REGISTRY = Derivation::register;

    private Marshals() { }

    // Calling this method initializes the built-ins before the first lookup or registration
    static void init() { }

    @SuppressWarnings("unchecked")
    private static <T> void registerPrimitive(Class<?> primitive, Class<T> boxed, Marshal<T> marshal) {
        Derivation.register((Class<T>) primitive, marshal);
        Derivation.register(boxed, marshal);
    }

}
