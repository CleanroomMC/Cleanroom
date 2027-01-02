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

import org.jspecify.annotations.Nullable;

import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.util.function.Function;

/**
 * Marshals a value to bytes and unmarshals it back. Use {@link #of(Class)} to look up or derive a marshal,
 * {@link Marshals} for built-in values and {@link MarshalRegistry} during the mod setup event
 * {@code com.cleanroommc.cleanroom.mod.MarshalRegistryEvent} to supply a default for your type.
 * <p>
 * {@link #toBytes} and {@link #fromBytes} rethrow every {@link RuntimeException} as {@link MarshalException}.
 * Calling {@link #marshal} or {@link #unmarshal}, directly or through a {@link BytesWriter} or {@link BytesReader},
 * lets them through unwrapped.
 */
public interface Marshal<T> extends Marshaller<T>, Unmarshaller<T> {

    static <T> Marshal<T> of(Marshaller<T> marshaller, Unmarshaller<T> unmarshaller) {
        return new SimpleMarshal<>(marshaller, unmarshaller);
    }

    /**
     * Finds the marshal already registered for {@code type}, or derives one for a supported type. Lookup leaves the
     * type uninitialized. Register custom marshals explicitly before asking for them here.
     *
     * @throws MarshalException when {@code type} has no registered or derived marshal
     */
    static <T> Marshal<T> of(Class<T> type) {
        return Derivation.of(type);
    }

    /**
     * Resolves the captured type including nested {@code @Nullable} annotations.
     * For example, {@code Marshal.of(new Marshal.Type<List<String>>() {})}.
     */
    static <T> Marshal<T> of(Type<T> type) {
        return Derivation.of(type);
    }

    /**
     * Finds the registered marshal for this record or derives one from its components in declaration order,
     * through its canonical constructor.
     * Each component's marshal is found as {@link #of(Class)} finds it
     * with {@code @Nullable} components written behind a flag.
     * <p>
     * The parts resolve on first use, allowing records to refer to each other or to themselves. Register custom
     * component marshals before that first use.
     * <p>
     * The bytes start with the component count, so components may be appended. Reading older bytes fills each
     * appended component with null when it is {@code @Nullable}, zero for a primitive, or empty for an array,
     * collection, map or {@link java.util.Optional}. Any other appended component fails to read older bytes.
     * The compact constructor can replace the filled value with a real default.
     * Bytes from a newer layout with more components are refused.
     * Reordering, removing or retyping components still changes the layout.
     */
    static <R extends Record> Marshal<R> record(Class<R> type) {
        return Derivation.of(type);
    }

    /**
     * The ordinal of a constant. Its {@link #nullable} form folds null into the ordinal, so it takes no extra byte.
     */
    static <E extends Enum<E>> Marshal<E> constant(Class<E> type) {
        return new Derivation.Constant<>(type);
    }

    /**
     * Registers this encoding during the registry event and returns the default that won.
     */
    default Marshal<T> registerAs(MarshalRegistry registry, Class<T> type) {
        return registry.register(type, this);
    }

    default Marshal<@Nullable T> nullable() {
        return of((out, value) -> out.nullable(value, this), in -> in.nullable(this));
    }

    /**
     * Transformation of types from the same bytes.
     */
    default <R> Marshal<R> xmap(Function<? super T, ? extends R> to, Function<? super R, ? extends T> from) {
        return of((out, value) -> marshal(out, from.apply(value)), in -> to.apply(unmarshal(in)));
    }

    /**
     * Captures a concrete type argument through a direct subclass.
     */
    abstract class Type<T> {

        final AnnotatedType type;

        protected Type() {
            if (getClass().getSuperclass() != Type.class
                    || !(getClass().getAnnotatedSuperclass() instanceof AnnotatedParameterizedType parent)) {
                throw new MarshalException("Extend Marshal.Type<T> directly with a type argument");
            }
            this.type = parent.getAnnotatedActualTypeArguments()[0];
        }

    }

}
