/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.collect.TreeTraverser;
import com.google.common.graph.ValueGraph;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BinaryOperator;

/**
 * What the library loader's patches to ASM, Guava and commons-lang3 call.
 */
public final class Hooks {

    private static final int ASM4 = 4 << 16;
    private static final int ASM5 = 5 << 16;
    private static final int ASM9 = 9 << 16;
    private static final ObjSet<String> OUTDATED = ObjSet.concurrent();
    // A ClassValue lets a mod's visitor class and its loader unload
    private static final ClassValue<AtomicBoolean> OLD_METHOD_INSN = new ClassValue<>() {

        @Override
        protected AtomicBoolean computeValue(Class<?> type) {
            return new AtomicBoolean();
        }

    };
    private static final ClassValue<Boolean> OVERRIDES_OLD_METHOD_INSN = new ClassValue<>() {

        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && !c.getName().startsWith("org.objectweb.asm."); c = c.getSuperclass()) {
                try {
                    c.getDeclaredMethod("visitMethodInsn", int.class, String.class, String.class, String.class);
                    return true;
                } catch (NoSuchMethodException _) { }
            }
            return false;
        }

    };

    private static volatile BinaryOperator<String> commonSuperClass;
    private static volatile boolean anyOldMethodInsn;

    private Hooks() { }

    /**
     * Every ASM visitor constructor stores its API level through here. Below ASM9 a visitor throws on records,
     * sealed classes and nest members, which current classes carry.
     */
    public static int api(int api, Object visitor) {
        if (api >= ASM9) {
            return api;
        }
        if (api < ASM5 && OVERRIDES_OLD_METHOD_INSN.get(visitor.getClass())) {
            OLD_METHOD_INSN.get(visitor.getClass()).set(true);
            anyOldMethodInsn = true;
        }
        if (OUTDATED.add(visitor.getClass().getName())) {
            CleanroomLog.boot()
                    .debug("{} asks for ASM API {}, raised to ASM9", visitor.getClass().getName(), api >> 16);
        }
        return ASM9;
    }

    /**
     * ASM's {@code visitMethodInsn} methods read the API level through here. A visitor that asked for an API below
     * ASM5 and overrides the four-argument {@code visitMethodInsn} keeps getting calls there, as ASM does for it.
     */
    public static int methodInsnApi(int api, Object visitor) {
        return anyOldMethodInsn && OLD_METHOD_INSN.get(visitor.getClass()).get() ? ASM4 : api;
    }

    /**
     * {@code ClassWriter.getCommonSuperClass} asks here first. Null keeps ASM's default, which loads both classes.
     */
    public static String commonSuperClass(String type1, String type2) {
        BinaryOperator<String> resolver = commonSuperClass;
        return resolver == null ? null : resolver.apply(type1, type2);
    }

    /**
     * Set once the game loader exists, so writing a class loads nothing.
     */
    public static void commonSuperClass(BinaryOperator<String> resolver) {
        commonSuperClass = resolver;
    }

    /**
     * Guava 21's {@code ValueGraph.edgeValue}, which returned the value and threw when there was no edge.
     */
    public static Object edgeValue(ValueGraph<Object, Object> graph, Object nodeU, Object nodeV) {
        Object value = graph.edgeValueOrDefault(nodeU, nodeV, null);
        if (value == null) {
            throw new IllegalArgumentException("Edge connecting " + nodeU + " to " + nodeV
                            + " is not present in this graph.");
        }
        return value;
    }

    @SuppressWarnings("deprecation")
    public static TreeTraverser<File> fileTreeTraverser() {
        return TreeTraverser.using(file -> {
            File[] files = file.isDirectory() ? file.listFiles() : null;
            return files == null ? List.of() : List.of(files);
        });
    }

    /**
     * {@code FieldUtils}' field writes, which reach final fields through ImagineBreaker.
     */
    public static void set(Field field, Object owner, Object value) throws IllegalAccessException {
        if (!Modifier.isFinal(field.getModifiers())) {
            field.set(owner, value);
            return;
        }
        ImagineBreaker breaker = Index.get();
        if (Modifier.isStatic(field.getModifiers())) {
            breaker.ensureInitialized(field.getDeclaringClass());
        }
        breaker.set(owner, field, value);
    }

}
