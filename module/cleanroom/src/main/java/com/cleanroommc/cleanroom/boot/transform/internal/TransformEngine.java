/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform.internal;

import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassView;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.transform.TransformPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.AsmBackend.HierarchyLookup;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;

import org.jspecify.annotations.Nullable;

import java.lang.classfile.ClassFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Routes a plan to one of three backends, after its {@link CompiledPoolFilter} has let the class through:
 * <ol>
 *   <li>{@link SurgicalPatcher} edits the raw bytes without parsing the class</li>
 *   <li>{@link ClassFileBackend} takes plans that only remove and edit members</li>
 *   <li>{@link AsmBackend} takes every other plan</li>
 * </ol>
 * Respects {@code -Dcleanroom.transform.backend=auto|tier0|classfile|asm} for differential verification and benchmarking.
 */
public final class TransformEngine {

    private static final Mode DEFAULT_MODE = parseMode(System.getProperty("cleanroom.transform.backend", "auto"));
    private static final ClassFile DEFAULT_CLASS_FILE = ClassFile.of();
    private static final TransformEngine DEFAULT_ENGINE = new TransformEngine(DEFAULT_CLASS_FILE,
            TransformEngine::defaultCommonSuperClass, DEFAULT_MODE);

    private final ClassFile classFile;
    private final HierarchyLookup hierarchy;
    private final Mode mode;

    public TransformEngine(ClassFile classFile, HierarchyLookup hierarchy) {
        this(classFile, hierarchy, DEFAULT_MODE);
    }

    public TransformEngine(ClassFile classFile, HierarchyLookup hierarchy, Mode mode) {
        this.classFile = classFile;
        this.hierarchy = hierarchy;
        this.mode = mode;
    }

    public static TransformEngine defaultEngine() {
        return DEFAULT_ENGINE;
    }

    public static Mode parseMode(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "tier0" -> Mode.TIER0;
            case "classfile", "jdk" -> Mode.CLASSFILE;
            case "asm" -> Mode.ASM;
            default -> Mode.AUTO;
        };
    }

    private static String defaultCommonSuperClass(String type1, String type2) {
        if (type1.equals("java/lang/Object") || type2.equals("java/lang/Object")) {
            return "java/lang/Object";
        }
        ClassLoader cl = TransformEngine.class.getClassLoader();
        Class<?> c1;
        Class<?> c2;
        try {
            c1 = Class.forName(type1.replace('/', '.'), false, cl);
            c2 = Class.forName(type2.replace('/', '.'), false, cl);
        } catch (Throwable t) {
            return "java/lang/Object";
        }
        if (c1.isAssignableFrom(c2)) {
            return type1;
        }
        if (c2.isAssignableFrom(c1)) {
            return type2;
        }
        if (c1.isInterface() || c2.isInterface()) {
            return "java/lang/Object";
        }
        do {
            c1 = c1.getSuperclass();
        } while (c1 != null && !c1.isAssignableFrom(c2));
        return c1 == null ? "java/lang/Object" : c1.getName().replace('.', '/');
    }

    public Mode mode() {
        return mode;
    }

    public byte[] apply(CompiledPlan plan, byte[] bytes) {
        if (plan.isEmpty()) {
            return bytes;
        }
        CompiledPoolFilter implied = plan.impliedPoolFilter;
        if (implied != null && !implied.matches(bytes)) {
            return bytes;
        }
        if (plan.surgical && (mode == Mode.AUTO || mode == Mode.TIER0)) {
            byte[] out = SurgicalPatcher.tryApply(plan, bytes);
            if (out != SurgicalPatcher.FALLBACK) {
                return out;
            }
        }
        if (plan.memberOnly && (mode == Mode.AUTO || mode == Mode.CLASSFILE)) {
            return ClassFileBackend.apply(classFile, plan, bytes);
        }
        return AsmBackend.apply(plan, bytes, hierarchy);
    }

    /**
     * Executes a single {@link ClassTransformer} over raw bytes, creating a synthetic {@link ClassTarget} when
     * {@code target == null}.
     */
    public byte[] apply(ClassTransformer transformer, @Nullable ClassTarget target, byte[] bytes) {
        PoolFilter pf = transformer.poolFilter();
        if (pf != null && !pf.matches(bytes)) {
            return bytes;
        }
        TransformPlan staticPlan = transformer.plan();
        if (staticPlan != null) {
            return apply(staticPlan.unwrap(), bytes);
        }
        ClassTarget effective = target != null ? target : new SyntheticTarget(bytes);
        PlanRecorder recorder = PlanRecorder.borrow(bytes);
        try {
            transformer.transform(effective, recorder);
            if (recorder.isEmpty()) {
                return bytes;
            }
            return apply(recorder.compile(), bytes);
        } finally {
            recorder.release();
        }
    }

    /**
     * Fuses a list of already-recorded {@link CompiledPlan}s in a single pass.
     * Single-plan lists route through {@link #apply(CompiledPlan, byte[])} to reach the faster backends.
     */
    public byte[] applyFused(List<CompiledPlan> plans, byte[] bytes) {
        int n = plans.size();
        if (n == 0) {
            return bytes;
        }
        if (n == 1) {
            return apply(plans.getFirst(), bytes);
        }
        // Filter out empty or pool-prefilter-rejected plans
        List<CompiledPlan> active = null;
        for (int i = 0; i < n; i++) {
            CompiledPlan p = plans.get(i);
            if (p.isEmpty()) {
                continue;
            }
            if (active == null && p.impliedPoolFilter != null && !p.impliedPoolFilter.matches(bytes)) {
                continue;
            }
            if (active == null) {
                active = new ArrayList<>(n - i);
            }
            active.add(p);
        }
        if (active == null || active.isEmpty()) {
            return bytes;
        }
        if (active.size() == 1) {
            return apply(active.getFirst(), bytes);
        }
        // Surgical plans are patched one after another, and anything else fuses into one ASM pass
        if (mode == Mode.AUTO || mode == Mode.TIER0) {
            boolean allSurgical = true;
            for (int i = 0; i < active.size(); i++) {
                if (!active.get(i).surgical) {
                    allSurgical = false;
                    break;
                }
            }
            if (allSurgical) {
                byte[] cur = bytes;
                boolean fellBack = false;
                for (int i = 0; i < active.size(); i++) {
                    byte[] next = SurgicalPatcher.tryApply(active.get(i), cur);
                    if (next == SurgicalPatcher.FALLBACK) {
                        fellBack = true;
                        break;
                    }
                    cur = next;
                }
                if (!fellBack) {
                    return cur;
                }
            }
        }
        return AsmBackend.applyFused(active, bytes, hierarchy);
    }

    public enum Mode {

        AUTO,
        TIER0,
        CLASSFILE,
        ASM

    }

    private static final class SyntheticTarget implements ClassTarget {

        private final byte[] bytes;

        private @Nullable String name;

        SyntheticTarget(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public String name() {
            String n = name;
            if (n == null) {
                String read = RawClassReader.readThisClassName(bytes);
                name = n = read != null ? read : ClassView.of(bytes).name();
            }
            return n;
        }

        @Override
        public com.cleanroommc.cleanroom.boot.bedrock.@Nullable SourceScan source() {
            return null;
        }

        @Override
        public SourceIndex index() {
            return null;
        }

        @Override
        public boolean mixinRead() {
            return false;
        }

    }

}
