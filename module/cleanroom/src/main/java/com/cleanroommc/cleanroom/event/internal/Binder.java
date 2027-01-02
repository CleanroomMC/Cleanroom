/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.internal;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.LambdaConversionException;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;

/**
 * Turns a listener method into a method handle, and into a spun lambda class when the caller may define one.
 */
public final class Binder {

    private Binder() { }

    /**
     * Opens {@code method} through a private lookup into its class, or through {@code lookup} itself when the class
     * is out of reach.
     *
     * @throws IllegalArgumentException if {@code lookup} cannot reach the method
     */
    public static Opened open(MethodHandles.Lookup lookup, Method method) {
        try {
            MethodHandles.Lookup access = MethodHandles.privateLookupIn(method.getDeclaringClass(), lookup);
            return new Opened(access, access.unreflect(method));
        } catch (IllegalAccessException privateAccess) {
            try {
                return new Opened(lookup, lookup.unreflect(method));
            } catch (IllegalAccessException denied) {
                throw new IllegalArgumentException("Cannot access " + method + " through " + lookup
                                + "; supply a Lookup with access to its declaring class",
                        denied);
            }
        }
    }

    /**
     * Spins a class that implements {@code functional} by calling {@code handle}.
     *
     * @param receiver the type of the instance the factory takes, or null for a static method
     * @param erased   the functional method's erased type
     * @return the factory, which takes the receiver and returns the functional instance
     */
    public static MethodHandle spin(MethodHandles.Lookup access, Class<?> functional, String name, MethodType erased,
            MethodHandle handle, @Nullable Class<?> receiver) throws LambdaConversionException {
        MethodType factory = receiver == null
                ? MethodType.methodType(functional)
                : MethodType.methodType(functional, receiver);
        MethodType instantiated = (receiver == null
                ? handle.type()
                : handle.type().dropParameterTypes(0, 1)).changeReturnType(erased.returnType());
        return LambdaMetafactory.metafactory(access, name, factory, erased, handle, instantiated).getTarget();
    }

    /**
     * @param lookup the lookup that opened the handle, which a lambda class must be spun from
     */
    public record Opened(MethodHandles.Lookup lookup, MethodHandle handle) { }

}
