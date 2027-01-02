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

import com.cleanroommc.cleanroom.util.CleanroomLog;
import zone.rong.imaginebreaker.Index;

import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Names a listener callback the same way on every launch. A lambda's hidden class name ends in a per-launch address,
 * so it is cut back to the class that wrote the lambda. A method reference's target is read from the lambda class's
 * constant pool.
 */
public final class Callbacks {

    private static final String LAMBDA = "$$Lambda";
    // Identifier paths without dots, so a name never reads as a class or an ordinal in a selector
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9/_-]*");
    private static final ClassValue<String> NAMES = new ClassValue<>() {

        @Override
        protected String computeValue(Class<?> type) {
            String name = type.getName();
            return type.isHidden() ? name.substring(0, name.indexOf('/')) : name;
        }

    };
    private static final ClassValue<Site> SITES = new ClassValue<>() {

        @Override
        protected Site computeValue(Class<?> type) {
            String name = type.getName();
            if (!type.isHidden()) {
                return new Site(name, null, null, name);
            }
            int cut = name.indexOf(LAMBDA);
            String target = name.substring(0, cut > 0 ? cut : name.indexOf('/'));
            String[] reference = cut > 0 ? Pool.reference(type, target) : null;
            return reference == null
                    ? new Site(target, null, null, target + LAMBDA)
                    : new Site(target, reference[0], reference[1], reference[0] + "." + reference[1]);
        }

    };

    private Callbacks() { }

    public static Site site(Object callback) {
        return SITES.get(callback.getClass());
    }

    /**
     * The callback's class name without the per-launch part of a hidden class.
     */
    public static String className(Object callback) {
        return NAMES.get(callback.getClass());
    }

    /**
     * @throws IllegalArgumentException if {@code name} isn't lowercase letters, digits, {@code /}, {@code _} and
     *                                  {@code -} starting with a letter
     */
    public static String checkName(String name) {
        if (!NAME.matcher(Objects.requireNonNull(name, "name")).matches()) {
            throw new IllegalArgumentException("Invalid listener name '" + name + "', expected " + NAME.pattern());
        }
        return name;
    }

    /**
     * @param target   the class that wrote the callback, or the callback's own class when it isn't hidden
     * @param declared the class declaring the method a method reference points at
     * @param method   the method a method reference points at, never a synthetic lambda body
     * @param label    a readable name with no per-launch parts
     */
    public record Site(String target, @Nullable String declared, @Nullable String method, String label) { }

    private static final class Pool {

        private static final @Nullable MethodHandle POOL;
        private static final @Nullable MethodHandle SIZE;
        private static final @Nullable MethodHandle TAG;
        private static final @Nullable MethodHandle MEMBER;
        private static final @Nullable Object METHOD;
        private static final @Nullable Object INTERFACE_METHOD;

        static {
            MethodHandle pool = null;
            MethodHandle size = null;
            MethodHandle tag = null;
            MethodHandle member = null;
            Object method = null;
            Object interfaceMethod = null;
            try {
                MethodHandles.Lookup lookup = Index.get().trustedLookup();
                Class<?> type = Class.forName("jdk.internal.reflect.ConstantPool");
                @SuppressWarnings({ "rawtypes", "unchecked" })
                Class<Enum> tags = (Class<Enum>) Class.forName("jdk.internal.reflect.ConstantPool$Tag");
                pool = lookup.findVirtual(Class.class, "getConstantPool", MethodType.methodType(type))
                        .asType(MethodType.methodType(Object.class, Class.class));
                size = lookup.findVirtual(type, "getSize", MethodType.methodType(int.class))
                        .asType(MethodType.methodType(int.class, Object.class));
                tag = lookup.findVirtual(type, "getTagAt", MethodType.methodType(tags, int.class))
                        .asType(MethodType.methodType(Object.class, Object.class, int.class));
                member = lookup.findVirtual(type, "getMemberRefInfoAt", MethodType.methodType(String[].class,
                                int.class))
                        .asType(MethodType.methodType(String[].class, Object.class, int.class));
                method = Enum.valueOf(tags, "METHODREF");
                interfaceMethod = Enum.valueOf(tags, "INTERFACEMETHODREF");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                CleanroomLog.events().debug("Method references won't be named, the constant pool can't be read", e);
            }
            POOL = pool;
            SIZE = size;
            TAG = tag;
            MEMBER = member;
            METHOD = method;
            INTERFACE_METHOD = interfaceMethod;
        }

        /**
         * The first method a lambda class calls that isn't a constructor or its own.
         *
         * @return the declaring class and the method name, or null for a lambda body or an unreadable pool
         */
        static String @Nullable [] reference(Class<?> lambda, String target) {
            if (POOL == null) {
                return null;
            }
            try {
                Object pool = POOL.invokeExact(lambda);
                int size = (int) SIZE.invokeExact(pool);
                String own = (target + LAMBDA).replace('.', '/');
                for (int index = 1; index < size; index++) {
                    Object tag = TAG.invokeExact(pool, index);
                    if (tag != METHOD && tag != INTERFACE_METHOD) {
                        continue;
                    }
                    String[] info = (String[]) MEMBER.invokeExact(pool, index);
                    if (info[1].equals("<init>") || info[0].startsWith(own)) {
                        continue;
                    }
                    return info[1].startsWith("lambda$") ? null : new String[] { info[0].replace('/', '.'), info[1] };
                }
            } catch (Throwable e) {
                CleanroomLog.events().debug("Could not read the method reference of {}", lambda.getName(), e);
            }
            return null;
        }

    }

}
