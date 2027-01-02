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

import com.cleanroommc.cleanroom.boot.transform.CodeCapture;
import com.cleanroommc.cleanroom.boot.transform.CodeCursor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.transform.LabelRef;
import com.cleanroommc.cleanroom.boot.transform.MemberView;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedAnnotation;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedField;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedMethod;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AfterRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AnnotationRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.BetweenActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.BetweenRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.DelegateSpec;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.FrameMode;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MapReturnSpec;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MemberPolicy;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.RemapRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SequenceActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SequenceRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteAction;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteRule;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.bimap.objs.Obj2ObjBiMap;

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.InstructionAdapter;
import org.objectweb.asm.commons.LocalVariablesSorter;
import org.objectweb.asm.commons.Remapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Applies the plans that {@link SurgicalPatcher} doesn't take, with ASM visitors.
 * <ul>
 *   <li>All plans of a stage run between one reader and one writer.</li>
 *   <li>Unchanged methods are copied from the reader.</li>
 *   <li>Frames and maxs are only computed when an edit needs them.</li>
 *   <li>The input array itself is returned when nothing changes.</li>
 * </ul>
 */
public final class AsmBackend {

    // A hash collision only changes sampling frequency
    // Keeping the plan here would retain its callbacks
    private static final ThreadLocal<Sampling> SAMPLING = ThreadLocal.withInitial(Sampling::new);

    private AsmBackend() { }

    public static byte[] apply(CompiledPlan plan, byte[] input, HierarchyLookup hierarchy) {
        if (plan.isEmpty()) {
            return input;
        }
        return applyFused(List.of(plan), input, hierarchy);
    }

    /**
     * Fuses {@code plans} in order ({@code plans.get(0)} sees input, {@code plans.get(k-1)} feeds writer)
     * in a single {@link ClassReader} → {@link ClassVisitor} chain → {@link ClassWriter} pass.
     */
    public static byte[] applyFused(List<CompiledPlan> plans, byte[] input, HierarchyLookup hierarchy) {
        int n = plans.size();
        if (n == 0) {
            return input;
        }
        // A member predicate reads annotations from the class bytes, so its plan has to be the first of a pass
        for (int i = n - 1; i > 0; i--) {
            if (plans.get(i).testsMembers) {
                byte[] before = applyFused(plans.subList(0, i), input, hierarchy);
                return applyFused(plans.subList(i, n), before, hierarchy);
            }
        }
        FrameMode frameMode = FrameMode.NONE;
        boolean needMaxs = false;
        for (int i = 0; i < n; i++) {
            CompiledPlan p = plans.get(i);
            if (p.frameMode == FrameMode.COMPUTE_FRAMES) {
                frameMode = FrameMode.COMPUTE_FRAMES;
                break;
            }
            if (p.frameMode == FrameMode.COMPUTE_MAXS) {
                needMaxs = true;
            }
        }
        if (frameMode != FrameMode.COMPUTE_FRAMES && needMaxs) {
            frameMode = FrameMode.COMPUTE_MAXS;
        }
        int writerFlags = switch (frameMode) {
            case NONE -> 0;
            case COMPUTE_MAXS -> ClassWriter.COMPUTE_MAXS;
            case COMPUTE_FRAMES -> ClassWriter.COMPUTE_FRAMES;
        };
        boolean computeFrames = frameMode == FrameMode.COMPUTE_FRAMES;
        boolean expandFrames = !computeFrames && plansNeedLocals(plans);
        ClassReader reader = new ClassReader(input);
        ClassWriter writer = new ClassWriter(reader, writerFlags) {

            @Override
            protected String getCommonSuperClass(String type1, String type2) {
                return hierarchy.commonSuperClass(type1, type2);
            }

        };
        boolean[] dirty = { false };
        MethodFilter filter = null;
        ClassVisitor chain = writer;
        for (int i = n - 1; i >= 0; i--) {
            CompiledPlan plan = plans.get(i);
            if (!plan.isEmpty()) {
                if (filter == null && plan.requiredOpcode >= 0) {
                    Sampling sampling = SAMPLING.get();
                    int key = System.identityHashCode(plan);
                    if (sampling.planHash == key && sampling.remaining > 0) {
                        sampling.remaining--;
                    } else {
                        filter = new MethodFilter(input, reader.header, key);
                    }
                }
                chain = wrapPlan(plan, chain, dirty, computeFrames, filter, i == 0 && plan.testsMembers ? input : null);
            }
        }
        if (chain == writer) {
            return input;
        }
        reader.accept(filter == null ? chain : filter.wrap(chain), expandFrames ? ClassReader.EXPAND_FRAMES : 0);
        return dirty[0] ? writer.toByteArray() : input;
    }

    private static boolean plansNeedLocals(List<CompiledPlan> plans) {
        for (int i = 0; i < plans.size(); i++) {
            CompiledPlan p = plans.get(i);
            if (PlanClassVisitor.needsLocals(p, p.methodRules)) {
                return true;
            }
        }
        return false;
    }

    private static ClassVisitor wrapPlan(CompiledPlan plan, ClassVisitor delegate, boolean[] dirty,
            boolean computeFrames, @Nullable MethodFilter filter, byte @Nullable [] input) {
        ClassVisitor visitor = new PlanClassVisitor(plan, delegate, dirty, computeFrames, filter, input);
        RemapRule remap = plan.remap;
        if (remap != null) {
            Remapper asmRemapper = new Remapper(Opcodes.ASM9) {

                @Override
                public String map(String internalName) {
                    String mapped = remap.mapType(internalName);
                    if (!mapped.equals(internalName)) {
                        dirty[0] = true;
                    }
                    return mapped;
                }

                @Override
                public String mapMethodName(String owner, String name, String descriptor) {
                    if (!remap.methodNames().isEmpty()) {
                        String mapped = remap.methodNames().get(owner + '.' + name + descriptor);
                        if (mapped != null && !mapped.equals(name)) {
                            dirty[0] = true;
                            return mapped;
                        }
                    }
                    return name;
                }

                @Override
                public String mapFieldName(String owner, String name, String descriptor) {
                    if (!remap.fieldNames().isEmpty()) {
                        String mapped = remap.fieldNames().get(owner + '.' + name + ':' + descriptor);
                        if (mapped != null && !mapped.equals(name)) {
                            dirty[0] = true;
                            return mapped;
                        }
                    }
                    return name;
                }

                @Override
                public Object mapValue(Object value) {
                    if ((remap.remapStrings() || !remap.stringMappers().isEmpty()) && value instanceof String s) {
                        String mapped = remap.mapStringValue(s);
                        if (mapped != null) {
                            dirty[0] = true;
                            return mapped;
                        }
                    }
                    return super.mapValue(value);
                }

            };
            if (remap.droppedInnerClasses().isEmpty()) {
                visitor = new ClassRemapper(visitor, asmRemapper);
            } else {
                visitor = new ClassRemapper(visitor, asmRemapper) {

                    @Override
                    public void visitInnerClass(String name, @Nullable String outerName, @Nullable String innerName,
                            int access) {
                        if (remap.droppedInnerClasses().contains(name)) {
                            dirty[0] = true;
                            return;
                        }
                        super.visitInnerClass(name, outerName, innerName, access);
                    }

                };
            }
        }
        return visitor;
    }

    private static Object toAsmConst(Object value) {
        if (value instanceof Descriptor.ClassConstant cc) {
            return cc.internalName().startsWith("[")
                    ? Type.getType(cc.internalName())
                    : Type.getObjectType(cc.internalName());
        }
        if (value instanceof Descriptor.MethodTypeConstant mt) {
            return Type.getMethodType(mt.descriptor());
        }
        if (value instanceof Descriptor.MethodHandle mh) {
            return toHandle(mh);
        }
        return value;
    }

    private static Handle toHandle(Descriptor.MethodHandle mh) {
        return new Handle(mh.kind().tag(), mh.owner(), mh.name(), mh.descriptor(), mh.isInterface());
    }

    private static void emitAddedAnnotations(List<AnnotationRule> rules, boolean[] dirty, AnnotationFactory factory) {
        for (AnnotationRule rule : rules) {
            if (!rule.addedAnnotations().isEmpty()) {
                emitAddedAnnotations(rule, dirty, factory);
            }
        }
    }

    private static void emitAddedAnnotations(AnnotationRule rule, boolean[] dirty, AnnotationFactory factory) {
        for (AddedAnnotation aa : rule.addedAnnotations()) {
            dirty[0] = true;
            AnnotationVisitor av = factory.visit(aa.descriptor(), aa.visible());
            if (av != null) {
                writeAnnotationValues(av, aa.values());
                av.visitEnd();
            }
        }
    }

    private static void writeAnnotationValues(AnnotationVisitor av, Map<String, Object> values) {
        for (var entry : values.entrySet()) {
            writeAnnotationElement(av, entry.getKey(), entry.getValue());
        }
    }

    private static void writeAnnotationElement(AnnotationVisitor av, @Nullable String name, Object value) {
        if (value instanceof List<?> list) {
            AnnotationVisitor arr = av.visitArray(name);
            if (arr != null) {
                for (Object elem : list) {
                    writeAnnotationElement(arr, null, elem);
                }
                arr.visitEnd();
            }
        } else if (value instanceof Object[] array) {
            AnnotationVisitor arr = av.visitArray(name);
            if (arr != null) {
                for (Object elem : array) {
                    writeAnnotationElement(arr, null, elem);
                }
                arr.visitEnd();
            }
        } else if (value instanceof Descriptor.ClassConstant cc) {
            av.visit(name, toAsmConst(cc));
        } else if (value instanceof MemberView.AnnotationView nested) {
            AnnotationVisitor nv = av.visitAnnotation(name, nested.descriptor());
            if (nv != null) {
                writeAnnotationValues(nv, nested.values());
                nv.visitEnd();
            }
        } else {
            av.visit(name, value);
        }
    }

    /**
     * Visits an annotation through {@code rules}, or returns {@code null} if one of them removes it.
     */
    private static @Nullable AnnotationVisitor visitRewritten(AnnotationFactory next, String descriptor,
            boolean visible, List<AnnotationRule> rules, boolean[] dirty) {
        for (AnnotationRule rule : rules) {
            if (rule.removedDescriptors().contains(descriptor)) {
                dirty[0] = true;
                return null;
            }
            descriptor = mapDescriptor(rule, descriptor, dirty);
        }
        AnnotationVisitor visitor = next.visit(descriptor, visible);
        if (visitor == null) {
            return null;
        }
        // Wrapped back to front, so that the first rule sees each value first
        for (int i = rules.size() - 1; i >= 0; i--) {
            visitor = new RewritingAnnotationVisitor(visitor, rules.get(i), dirty);
        }
        return visitor;
    }

    private static String mapDescriptor(AnnotationRule rule, String descriptor, boolean[] dirty) {
        String mapped = rule.rewriteDescriptor(descriptor);
        if (mapped == null || mapped.equals(descriptor)) {
            return descriptor;
        }
        dirty[0] = true;
        return mapped;
    }

    @FunctionalInterface
    public interface HierarchyLookup {

        String commonSuperClass(String type1, String type2);

    }

    @FunctionalInterface
    private interface AnnotationFactory {

        @Nullable
        AnnotationVisitor visit(String descriptor, boolean visible);

    }

    private static final class Sampling {

        int planHash;
        int remaining;
        boolean dense;

    }

    // Only the reader advances the member offset
    // Removed methods still advance it and generated methods never do
    private static final class MethodFilter extends ClassVisitor {

        private final byte[] input;
        private final int key;

        private int start;
        private int end;
        private int hits;
        private boolean skipped;
        private boolean original;

        MethodFilter(byte[] input, int header, int key) {
            super(Opcodes.ASM9);
            this.input = input;
            this.key = key;
            int fields = header + 8 + 2 * RawClassReader.u2(input, header + 6);
            end = fields + 2;
            for (int i = RawClassReader.u2(input, fields); i > 0; i--) {
                end = RawClassReader.skipAttributes(input, input.length, end + 6);
                if (end < 0) {
                    return;
                }
            }
            end += 2;
        }

        @Override
        public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                @Nullable String signature, String @Nullable [] exceptions) {
            if (hits < 2 && end >= 0) {
                start = end + 8;
                end = RawClassReader.skipAttributes(input, input.length, end + 6);
                original = end >= 0;
            }
            MethodVisitor visitor = super.visitMethod(access, name, descriptor, signature, exceptions);
            original = false;
            return visitor;
        }

        @Override
        public void visitEnd() {
            super.visitEnd();
            Sampling sampling = SAMPLING.get();
            boolean dense = !skipped && hits >= 2;
            // Require two dense classes and retry on an odd interval to avoid following one half of alternating input
            sampling.remaining = dense && sampling.planHash == key && sampling.dense ? 14 : 0;
            sampling.planHash = key;
            sampling.dense = dense;
        }

        ClassVisitor wrap(ClassVisitor chain) {
            cv = chain;
            return this;
        }

        boolean excludes(int opcode) {
            // Operands and metadata can cause false positives, which just take the ordinary visitor path
            for (int pos = start; pos < end; pos++) {
                if (input[pos] == (byte) opcode) {
                    hits++;
                    return false;
                }
            }
            hits = 0;
            skipped = true;
            return true;
        }

    }

    private static final class PlanClassVisitor extends ClassVisitor {

        private static final boolean[] NO_ADDITIONS = new boolean[0];

        private final CompiledPlan plan;
        private final @Nullable MethodFilter filter;
        private final boolean[] dirty;
        private final boolean computeFrames;
        private final boolean[] seenFields;
        private final boolean[] seenMethods;
        private final MemberEdits edits;

        private @Nullable BodyRules body;

        private @Nullable String className;
        private int fieldIndex;
        private int methodIndex;

        PlanClassVisitor(CompiledPlan plan, ClassVisitor delegate, boolean[] dirty, boolean computeFrames,
                @Nullable MethodFilter filter, byte @Nullable [] input) {
            super(Opcodes.ASM9, delegate);
            this.plan = plan;
            this.filter = filter;
            edits = new MemberEdits(plan, input);
            seenFields = plan.addedFields.isEmpty() ? NO_ADDITIONS : new boolean[plan.addedFields.size()];
            seenMethods = plan.addedMethods.isEmpty() ? NO_ADDITIONS : new boolean[plan.addedMethods.size()];
            this.dirty = dirty;
            this.computeFrames = computeFrames;
        }

        private static boolean needsLocals(CompiledPlan plan, List<MethodRule> matched) {
            if (plan.frameMode == FrameMode.NONE) {
                return false;
            }
            for (MethodRule mr : matched) {
                if (plan.preserveFrames
                        && !plan.forceFrames
                        && !plan.forceMaxs
                        && !mr.recomputeFrames()
                        && !mr.recomputeMaxs()) {
                    continue;
                }
                if (ruleNeedsLocals(mr)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean ruleNeedsLocals(MethodRule mr) {
            if (mr.replaceBody() != null
                    || !mr.entryHooks().isEmpty()
                    || !mr.returnHooks().isEmpty()
                    || !mr.cursors().isEmpty()
                    || !mr.betweenRules().isEmpty()) {
                return true;
            }
            for (SiteRule sr : mr.siteRules()) {
                SiteActionKind k = sr.action().kind();
                if (k == SiteActionKind.REPLACE_EMIT
                        || k == SiteActionKind.INSERT_BEFORE
                        || k == SiteActionKind.INSERT_AFTER
                        || k == SiteActionKind.WRAP_TRY_CATCH) {
                    return true;
                }
            }
            for (AfterRule ar : mr.afterRules()) {
                SiteActionKind k = ar.action().kind();
                if (k == SiteActionKind.REPLACE_EMIT
                        || k == SiteActionKind.INSERT_BEFORE
                        || k == SiteActionKind.INSERT_AFTER
                        || k == SiteActionKind.WRAP_TRY_CATCH) {
                    return true;
                }
            }
            for (SequenceRule sq : mr.sequenceRules()) {
                if (sq.kind() == SequenceActionKind.REPLACE_BOTH
                        || sq.kind() == SequenceActionKind.REPLACE_SECOND_EMIT) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void visit(int version, int access, String name, @Nullable String signature, @Nullable String superName,
                String @Nullable [] interfaces) {
            this.className = name;
            int nextAccess = (access & ~plan.classFlagsRemove) | plan.classFlagsAdd;
            if (nextAccess != access) {
                dirty[0] = true;
            }
            String nextSuper = superName;
            if (plan.newSuperclass != null && !plan.newSuperclass.equals(superName)) {
                nextSuper = plan.newSuperclass;
                dirty[0] = true;
            }
            String[] nextIfaces = interfaces;
            if (!plan.addedInterfaces.isEmpty()
                    || !plan.removedInterfaces.isEmpty()
                    || !plan.replacedInterfaces.isEmpty()) {
                List<String> list = new ArrayList<>((interfaces == null ? 0 : interfaces.length)
                                + plan.addedInterfaces.size());
                boolean changed = false;
                if (interfaces != null) {
                    for (String iface : interfaces) {
                        if (plan.removedInterfaces.contains(iface)) {
                            changed = true;
                        } else {
                            String replaced = null;
                            for (String[] pair : plan.replacedInterfaces) {
                                if (pair[0].equals(iface)) {
                                    replaced = pair[1];
                                    break;
                                }
                            }
                            if (replaced != null) {
                                list.add(replaced);
                                changed = true;
                            } else {
                                list.add(iface);
                            }
                        }
                    }
                }
                for (String[] pair : plan.replacedInterfaces) {
                    boolean found = false;
                    if (interfaces != null) {
                        for (String iface : interfaces) {
                            if (pair[0].equals(iface)) {
                                found = true;
                                break;
                            }
                        }
                    }
                    if (!found) {
                        throw new IllegalStateException("Cannot replace missing interface '" + pair[0] + "' on " + name
                                        + "; interface is not declared");
                    }
                }
                for (String add : plan.addedInterfaces) {
                    if (!list.contains(add)) {
                        list.add(add);
                        changed = true;
                    }
                }
                if (changed) {
                    dirty[0] = true;
                    nextIfaces = list.toArray(String[]::new);
                }
            }
            super.visit(version, nextAccess, name, signature, nextSuper, nextIfaces);
        }

        @Override
        public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            AnnotationRule rule = plan.classAnnotations;
            return rule == null
                    ? super.visitAnnotation(descriptor, visible)
                    : visitRewritten(super::visitAnnotation, descriptor, visible, List.of(rule), dirty);
        }

        @Override
        public @Nullable FieldVisitor visitField(int access, String name, String descriptor, @Nullable String signature,
                @Nullable Object value) {
            int index = fieldIndex++;
            boolean kept = edits.keepsField(index, access, name, descriptor);
            boolean replace = false;
            for (int i = 0; i < seenFields.length; i++) {
                AddedField field = plan.addedFields.get(i);
                String type = field.replaceOldType() == null ? field.type() : field.replaceOldType();
                if (field.name().equals(name) && type.equals(descriptor)) {
                    boolean replaces = field.policy() == MemberPolicy.REPLACE_STRICT
                            || field.policy() == MemberPolicy.PUT;
                    replace |= replaces;
                    // A removed field is free to be added again
                    seenFields[i] |= kept || replaces;
                }
            }
            if (replace || !kept) {
                dirty[0] = true;
                return null;
            }
            if (edits.flags != access || !edits.descriptor.equals(descriptor)) {
                dirty[0] = true;
            }
            FieldVisitor fv = super.visitField(edits.flags, name, edits.descriptor, signature, value);
            List<AnnotationRule> annRules = edits.annotations;
            if (fv == null || annRules == null) {
                return fv;
            }
            final List<AnnotationRule> rules = annRules;
            return new FieldVisitor(Opcodes.ASM9, fv) {

                @Override
                public @Nullable AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                    return visitRewritten(super::visitAnnotation, desc, visible, rules, dirty);
                }

                @Override
                public void visitEnd() {
                    emitAddedAnnotations(rules, dirty, super::visitAnnotation);
                    super.visitEnd();
                }

            };
        }

        @Override
        public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                @Nullable String signature, String @Nullable [] exceptions) {
            int index = methodIndex++;
            boolean kept = edits.keepsMethod(index, access, name, descriptor);
            boolean replace = false;
            for (int i = 0; i < seenMethods.length; i++) {
                AddedMethod method = plan.addedMethods.get(i);
                if (method.name().equals(name)
                        && (method.policy() == MemberPolicy.ADD_IF_NAME_ABSENT || method.type().equals(descriptor))) {
                    boolean replaces = (method.policy() == MemberPolicy.REPLACE_STRICT
                                    || method.policy() == MemberPolicy.PUT)
                            && (method.requireCapture() == null || !method.requireCapture().isEmpty());
                    replace |= replaces;
                    // A removed method is free to be added again
                    seenMethods[i] |= kept || replaces;
                }
            }
            if (replace || !kept) {
                dirty[0] = true;
                return null;
            }
            List<MethodRule> matched = edits.body;
            int nextAccess = edits.flags;
            String nextDesc = edits.descriptor;
            List<AnnotationRule> annRules = edits.annotations;
            boolean recompute = edits.recompute || plan.forceMaxs || plan.forceFrames;
            if (nextAccess != access || !nextDesc.equals(descriptor) || recompute) {
                dirty[0] = true;
            }

            // Downstream visitors are constructed before this visitor emits any instructions
            if (filter != null && filter.original) {
                if (plan.remap != null) {
                    filter.original = false;
                } else if (matched != null) {
                    if (plan.requiredOpcode >= 0 && filter.excludes(plan.requiredOpcode)) {
                        matched = null;
                    } else {
                        filter.original = false;
                    }
                }
            }
            MethodVisitor mv = super.visitMethod(nextAccess, name, nextDesc, signature, exceptions);
            if (mv == null) {
                return null;
            }
            if (matched == null && annRules == null) {
                // ASM copies a method with its old maxs when it gets the bare MethodWriter
                return recompute ? new MethodVisitor(Opcodes.ASM9, mv) { } : mv;
            }
            // Skip rewriting body on abstract/native methods
            if ((nextAccess & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0 || matched == null) {
                final List<AnnotationRule> finalAnn = annRules;
                return finalAnn == null
                        ? mv
                        : new MethodVisitor(Opcodes.ASM9, mv) {

                            @Override
                            public @Nullable AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                                return visitRewritten(super::visitAnnotation, desc, visible, finalAnn, dirty);
                            }

                            @Override
                            public void visitEnd() {
                                emitAddedAnnotations(finalAnn, dirty, super::visitAnnotation);
                                super.visitEnd();
                            }

                        };
            }
            if (body == null || !body.matches(matched)) {
                body = new BodyRules(matched);
            }
            boolean needsLvs = needsLocals(plan, matched);
            MethodVisitor rawMv = mv;
            MethodVisitor target = mv;
            LocalVariablesSorter lvs = null;
            if (needsLvs) {
                lvs = new LocalVariablesSorter(nextAccess, nextDesc, mv);
                target = lvs;
            }
            MemberView.MethodView methodView = new MemberView.MethodView(nextAccess, name, nextDesc, List.of(),
                    new byte[0], -1, 0);
            return new RuleMethodVisitor(rawMv, target, lvs, className, methodView, body, annRules, dirty,
                    computeFrames);
        }

        @Override
        public void visitEnd() {
            for (int i = 0; i < seenFields.length; i++) {
                AddedField af = plan.addedFields.get(i);
                String matchKey = af.matchKey();
                boolean exists = seenFields[i];
                switch (af.policy()) {
                    case ADD_STRICT -> {
                        if (exists) {
                            throw new IllegalStateException("Field '" + matchKey + "' already exists on " + className
                                            + "; use addFieldIfAbsent, replaceField, or putField");
                        }
                    }
                    case ADD_IF_ABSENT, ADD_IF_NAME_ABSENT -> {
                        if (exists) {
                            CleanroomLog.boot()
                                    .debug("Skipping addFieldIfAbsent '{}' on {}: already exists", matchKey, className);
                            TransformHistory.auditEvent(className == null ? "?" : className, "addFieldIfAbsent",
                                    "skipped existing field " + matchKey);
                            continue;
                        }
                    }
                    case REPLACE_STRICT -> {
                        if (!exists) {
                            throw new IllegalStateException("Cannot replace missing field '" + matchKey + "' on "
                                            + className + "; use putField to add or replace");
                        }
                    }
                    case PUT -> { }
                    default -> { }
                }
                dirty[0] = true;
                FieldVisitor fv = super.visitField(af.flags(), af.name(), af.type(), null, null);
                if (fv != null) {
                    fv.visitEnd();
                }
            }
            for (int i = 0; i < seenMethods.length; i++) {
                AddedMethod am = plan.addedMethods.get(i);
                if (am.requireCapture() != null && am.requireCapture().isEmpty()) {
                    CleanroomLog.boot()
                            .debug("Skipping addMethodIfCaptured '{}' on {}: capture is empty", am.name(), className);
                    continue;
                }
                String desc = am.type();
                String key = am.name() + desc;
                boolean exists = seenMethods[i];
                switch (am.policy()) {
                    case ADD_STRICT -> {
                        if (exists) {
                            throw new IllegalStateException("Method '" + key + "' already exists on " + className
                                            + "; use addMethodIfAbsent, replaceMethod, or putMethod");
                        }
                    }
                    case ADD_IF_ABSENT -> {
                        if (exists) {
                            CleanroomLog.boot()
                                    .debug("Skipping addMethodIfAbsent '{}' on {}: already exists", key, className);
                            TransformHistory.auditEvent(className == null ? "?" : className, "addMethodIfAbsent",
                                    "skipped existing method " + key);
                            continue;
                        }
                    }
                    case ADD_IF_NAME_ABSENT -> {
                        if (exists) {
                            CleanroomLog.boot()
                                    .debug("Skipping addMethodIfNameAbsent '{}' on {}: name exists", am.name(),
                                            className);
                            TransformHistory.auditEvent(className == null ? "?" : className, "addMethodIfNameAbsent",
                                    "skipped existing method name " + am.name());
                            continue;
                        }
                    }
                    case REPLACE_STRICT -> {
                        if (!exists) {
                            throw new IllegalStateException("Cannot replace missing method '" + key + "' on "
                                            + className + "; use putMethod to add or replace");
                        }
                    }
                    case PUT -> { }
                    default -> { }
                }
                dirty[0] = true;
                MethodVisitor mv = super.visitMethod(am.flags(), am.name(), desc, null, null);
                if (mv != null) {
                    if (am.annotations() != null) {
                        emitAddedAnnotations(am.annotations(), dirty, mv::visitAnnotation);
                    }
                    mv.visitCode();
                    AsmCodeEmitter emitter = new AsmCodeEmitter(mv, mv, null, am.flags(), am.type(), true);
                    am.body().accept(emitter);
                    emitter.finishTryCatches();
                    mv.visitMaxs(0, 0);
                    mv.visitEnd();
                }
            }
            if (plan.classAnnotations != null && !plan.classAnnotations.addedAnnotations().isEmpty()) {
                emitAddedAnnotations(plan.classAnnotations, dirty, super::visitAnnotation);
            }
            super.visitEnd();
        }

    }

    private static final class RewritingAnnotationVisitor extends AnnotationVisitor {

        private final AnnotationRule rule;
        private final boolean[] dirty;

        RewritingAnnotationVisitor(AnnotationVisitor delegate, AnnotationRule rule, boolean[] dirty) {
            super(Opcodes.ASM9, delegate);
            this.rule = rule;
            this.dirty = dirty;
        }

        @Override
        public void visit(@Nullable String name, Object value) {
            if (value instanceof String s) {
                String next = rule.rewriteString(s);
                if (next != null) {
                    dirty[0] = true;
                    super.visit(name, next);
                    return;
                }
            }
            super.visit(name, value);
        }

        @Override
        public @Nullable AnnotationVisitor visitAnnotation(String name, String descriptor) {
            AnnotationVisitor av = super.visitAnnotation(name, mapDescriptor(rule, descriptor, dirty));
            return av == null ? null : new RewritingAnnotationVisitor(av, rule, dirty);
        }

        @Override
        public @Nullable AnnotationVisitor visitArray(String name) {
            AnnotationVisitor av = super.visitArray(name);
            return av == null ? null : new RewritingAnnotationVisitor(av, rule, dirty);
        }

    }

    /**
     * Only the immutable rule lists are shared. Cursors and match state belong to each method.
     */
    private static final class BodyRules {

        private final List<MethodRule> rules;
        private final List<BiConsumer<MemberView.MethodView, CodeEmitter>> entryHooks;
        private final List<BiConsumer<InstructionView, CodeEmitter>> returnHooks;
        private final List<MapReturnSpec> returnMaps;
        private final List<SiteRule> siteRules;
        private final List<AfterRule> afterRules;
        private final List<SequenceRule> sequenceRules;
        private final List<BetweenRule> betweenRules;
        private final List<Supplier<CodeCursor>> cursors;

        BodyRules(List<MethodRule> rules) {
            this.rules = rules;
            entryHooks = combine(rules, MethodRule::entryHooks);
            returnHooks = combine(rules, MethodRule::returnHooks);
            returnMaps = combine(rules, MethodRule::returnMaps);
            siteRules = combine(rules, MethodRule::siteRules);
            afterRules = combine(rules, MethodRule::afterRules);
            sequenceRules = combine(rules, MethodRule::sequenceRules);
            betweenRules = combine(rules, MethodRule::betweenRules);
            cursors = combine(rules, MethodRule::cursors);
        }

        private static <T> List<T> combine(List<MethodRule> rules, Function<MethodRule, List<T>> select) {
            List<T> first = select.apply(rules.getFirst());
            List<T> merged = null;
            for (int i = 1; i < rules.size(); i++) {
                List<T> next = select.apply(rules.get(i));
                if (next.isEmpty()) {
                    continue;
                }
                if (first.isEmpty()) {
                    first = next;
                    continue;
                }
                if (merged == null) {
                    merged = new ArrayList<>(first);
                }
                merged.addAll(next);
            }
            return merged == null ? first : List.copyOf(merged);
        }

        boolean matches(List<MethodRule> matched) {
            if (rules == matched) {
                return true;
            }
            if (rules.size() != matched.size()) {
                return false;
            }
            for (int i = 0; i < rules.size(); i++) {
                if (rules.get(i) != matched.get(i)) {
                    return false;
                }
            }
            return true;
        }

    }

    /**
     * Applies the instruction rules to one method.
     */
    private static final class RuleMethodVisitor extends MethodVisitor {

        private final MethodVisitor target;
        private final @Nullable LocalVariablesSorter lvs;
        private final @Nullable String ownerClass;
        private final MemberView.MethodView methodView;
        private final BodyRules body;
        private final @Nullable List<AnnotationRule> annRules;
        private final boolean[] dirty;
        private final boolean computeFrames;
        private final AsmCodeEmitter emitter;
        private final AsmInsnView cursor = new AsmInsnView();

        private final List<CodeCursor> cursors;

        private @Nullable List<OriginalTryBlock> originalTryBlocks;
        private boolean replacingBody;
        private @Nullable BiConsumer<MemberView.MethodView, CodeEmitter> bodyReplacer;
        private @Nullable DelegateSpec delegateSpec;

        // Per-rule runtime state
        private int[] siteHits;
        private int[] siteMatched;
        private boolean[] afterArmed;
        private int[] afterDist;
        private boolean[] afterFired;
        private int[] afterHits;
        private int[] afterMatched;
        private @Nullable InstructionView seqHeld;
        private @Nullable List<Object> seqMeta;
        private boolean[] seqPending;
        private boolean[] seqFired;
        private boolean[] betweenActive;
        private boolean[] betweenDone;
        private @Nullable List<Object>[] betweenBuf;
        private boolean codeStarted;

        @SuppressWarnings("unchecked")
        RuleMethodVisitor(MethodVisitor rawMv, MethodVisitor target, @Nullable LocalVariablesSorter lvs,
                @Nullable String ownerClass, MemberView.MethodView methodView, BodyRules body,
                @Nullable List<AnnotationRule> annRules, boolean[] dirty, boolean computeFrames) {
            super(Opcodes.ASM9, target);
            this.target = target;
            this.lvs = lvs;
            this.ownerClass = ownerClass;
            this.methodView = methodView;
            this.body = body;
            this.annRules = annRules;
            this.dirty = dirty;
            this.computeFrames = computeFrames;

            for (int i = 0; i < body.rules.size(); i++) {
                MethodRule mr = body.rules.get(i);
                if (mr.replaceBody() != null) {
                    bodyReplacer = mr.replaceBody();
                    delegateSpec = null;
                    replacingBody = true;
                }
                if (mr.delegate() != null) {
                    delegateSpec = mr.delegate();
                    bodyReplacer = null;
                    replacingBody = true;
                }
            }
            this.emitter = new AsmCodeEmitter(rawMv, target, lvs, methodView.flags(), methodView.descriptor(),
                    replacingBody);
            if (body.cursors.isEmpty()) {
                cursors = List.of();
            } else {
                cursors = new ArrayList<>(body.cursors.size());
                for (Supplier<CodeCursor> factory : body.cursors) {
                    cursors.add(factory.get());
                }
            }
            if (!body.siteRules.isEmpty()) {
                siteHits = new int[body.siteRules.size()];
                siteMatched = new int[body.siteRules.size()];
            }
            if (!body.afterRules.isEmpty()) {
                afterArmed = new boolean[body.afterRules.size()];
                afterDist = new int[body.afterRules.size()];
                afterFired = new boolean[body.afterRules.size()];
                afterHits = new int[body.afterRules.size()];
                afterMatched = new int[body.afterRules.size()];
            }
            if (!body.sequenceRules.isEmpty()) {
                seqPending = new boolean[body.sequenceRules.size()];
                seqFired = new boolean[body.sequenceRules.size()];
            }
            if (!body.betweenRules.isEmpty()) {
                betweenActive = new boolean[body.betweenRules.size()];
                betweenDone = new boolean[body.betweenRules.size()];
                betweenBuf = new List[body.betweenRules.size()];
            }
        }

        @Override
        public @Nullable AnnotationVisitor visitAnnotation(String desc, boolean visible) {
            return annRules == null
                    ? super.visitAnnotation(desc, visible)
                    : visitRewritten(super::visitAnnotation, desc, visible, annRules, dirty);
        }

        @Override
        public void visitCode() {
            super.visitCode();
            codeStarted = true;
            if (replacingBody) {
                dirty[0] = true;
                if (bodyReplacer != null) {
                    bodyReplacer.accept(methodView, emitter);
                } else if (delegateSpec != null) {
                    emitDelegate(delegateSpec);
                }
                emitter.finishTryCatches();
                // The reader still walks the old code, and without a delegate those calls go nowhere
                mv = null;
                return;
            }
            if (!body.entryHooks.isEmpty()) {
                dirty[0] = true;
                for (BiConsumer<MemberView.MethodView, CodeEmitter> hook : body.entryHooks) {
                    hook.accept(methodView, emitter);
                }
            }
            for (CodeCursor c : cursors) {
                c.start(emitter);
            }
        }

        @Override
        public void visitInsn(int opcode) {
            cursor.setSimple(opcode);
            dispatch();
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            cursor.setIntInsn(opcode, operand);
            dispatch();
        }

        @Override
        public void visitVarInsn(int opcode, int varIndex) {
            cursor.setVarInsn(opcode, varIndex);
            dispatch();
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            cursor.setTypeInsn(opcode, type);
            dispatch();
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            cursor.setFieldInsn(opcode, owner, name, descriptor);
            dispatch();
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            cursor.setMethodInsn(opcode, owner, name, descriptor, isInterface);
            dispatch();
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                Object... bootstrapMethodArguments) {
            cursor.setInvokeDynamic(name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments);
            dispatch();
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            cursor.setJumpInsn(opcode, emitter.refFor(label));
            dispatch();
        }

        @Override
        public void visitLabel(Label label) {
            if (!body.betweenRules.isEmpty()) {
                for (int i = 0; i < body.betweenRules.size(); i++) {
                    BetweenRule br = body.betweenRules.get(i);
                    if (betweenActive[i] && br.kind() == BetweenActionKind.LIFT && br.abortOnLabel()) {
                        finishBetween(i, br, false);
                        target.visitLabel(label);
                        return;
                    }
                    if (betweenActive[i] && br.kind() == BetweenActionKind.LIFT && betweenBuf[i] != null) {
                        betweenBuf[i].add(emitter.refFor(label));
                        return;
                    }
                }
            }
            if (keepHeldAcrossMetadata()) {
                addSeqMeta(label);
                return;
            }
            super.visitLabel(label);
        }

        @Override
        public void visitLdcInsn(Object value) {
            cursor.setLdc(value);
            dispatch();
        }

        @Override
        public void visitIincInsn(int varIndex, int increment) {
            cursor.setIinc(varIndex, increment);
            dispatch();
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            flushHeldSequence();
            advanceAfterRules();
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            flushHeldSequence();
            advanceAfterRules();
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            cursor.setMultiANewArray(descriptor, numDimensions);
            dispatch();
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
            if (keepHeldAcrossMetadata()) {
                if (!computeFrames) {
                    addSeqMeta(new FrameMeta(type, numLocal, local == null
                                    ? null
                                    : Arrays.copyOf(local, Math.min(numLocal, local.length)),
                            numStack, stack == null ? null : Arrays.copyOf(stack, Math.min(numStack, stack.length))));
                }
                return;
            }
            if (!computeFrames) {
                super.visitFrame(type, numLocal, local, numStack, stack);
            }
        }

        @Override
        public void visitLineNumber(int line, Label start) {
            if (keepHeldAcrossMetadata()) {
                addSeqMeta(new LineMeta(line, start));
                return;
            }
            super.visitLineNumber(line, start);
        }

        @Override
        public @Nullable AnnotationVisitor visitInsnAnnotation(int typeRef, TypePath typePath, String descriptor,
                boolean visible) {
            flushHeldSequence();
            disarmStrictAfterRules();
            return super.visitInsnAnnotation(typeRef, typePath, descriptor, visible);
        }

        @Override
        public void visitLocalVariable(String name, String descriptor, @Nullable String signature, Label start,
                Label end, int index) {
            super.visitLocalVariable(name, descriptor, signature, start, end, index);
        }

        @Override
        public void visitTryCatchBlock(Label start, Label end, Label handler, @Nullable String type) {
            if (originalTryBlocks == null) {
                originalTryBlocks = new ArrayList<>(2);
            }
            originalTryBlocks.add(new OriginalTryBlock(start, end, handler, type));
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            if (!replacingBody && codeStarted) {
                if (!body.betweenRules.isEmpty()) {
                    for (int i = 0; i < body.betweenRules.size(); i++) {
                        if (betweenActive[i]) {
                            finishBetween(i, body.betweenRules.get(i), false);
                        }
                    }
                }
                flushHeldSequence();
                for (CodeCursor c : cursors) {
                    c.end(emitter);
                }
                // Inner tryCatch/wrapTryCatch handlers must precede outer original handlers in JVMS exception table
                emitter.finishTryCatches();
                if (originalTryBlocks != null) {
                    for (OriginalTryBlock tb : originalTryBlocks) {
                        super.visitTryCatchBlock(tb.start, tb.end, tb.handler, tb.type);
                    }
                    originalTryBlocks = null;
                }
                for (int i = 0; i < body.siteRules.size(); i++) {
                    checkMatches(body.siteRules.get(i).expectCount(), siteMatched[i]);
                }
                for (int i = 0; i < body.afterRules.size(); i++) {
                    checkMatches(body.afterRules.get(i).expectCount(), afterMatched[i]);
                }
            }
            target.visitMaxs(maxStack, maxLocals);
        }

        @Override
        public void visitEnd() {
            if (annRules != null) {
                emitAddedAnnotations(annRules, dirty, target::visitAnnotation);
            }
            target.visitEnd();
        }

        private void emitDelegate(DelegateSpec spec) {
            boolean isStatic = (methodView.flags() & Opcodes.ACC_STATIC) != 0;
            String methodType = methodView.descriptor();
            int slot = 0;
            if (!isStatic) {
                emitter.aload(0);
                slot = 1;
            }
            for (String pt : Descriptor.parameterTypes(methodType)) {
                emitter.loadLocal(pt, slot);
                slot += Descriptor.slotSize(pt);
            }
            emitter.invokeStatic(spec.owner(), spec.name(), spec.targetType());
            String ret = Descriptor.returnType(methodType);
            if (Descriptor.VOID.equals(ret)) {
                emitter.returnVoid();
            } else {
                emitter.returnValue(ret);
            }
        }

        private void dispatch() {
            if (replacingBody) {
                return;
            }
            // 1. Between rules (region drop / nop / replace / lift)
            if (!body.betweenRules.isEmpty()) {
                for (int i = 0; i < body.betweenRules.size(); i++) {
                    BetweenRule br = body.betweenRules.get(i);
                    if (!betweenActive[i]) {
                        if (!betweenDone[i] && br.start().test(cursor)) {
                            betweenActive[i] = true;
                            if (br.kind() == BetweenActionKind.LIFT) {
                                betweenBuf[i] = new ArrayList<>();
                                betweenBuf[i].add(cursor.snapshot());
                            } else if (br.inclusive()) {
                                dirty[0] = true;
                                if (br.kind() == BetweenActionKind.NOP) {
                                    target.visitInsn(Opcodes.NOP);
                                }
                            } else {
                                emitter.emitOriginal(cursor);
                            }
                            if (br.end().test(cursor)) {
                                finishBetween(i, br, true);
                            }
                            return;
                        }
                    } else {
                        boolean isEnd = br.end().test(cursor);
                        if (br.kind() == BetweenActionKind.LIFT) {
                            if (isEnd && !br.inclusive()) {
                                finishBetween(i, br, true);
                                emitter.emitOriginal(cursor);
                            } else {
                                betweenBuf[i].add(cursor.snapshot());
                                if (isEnd) {
                                    finishBetween(i, br, true);
                                }
                            }
                        } else if (isEnd) {
                            if (!br.inclusive()) {
                                finishBetween(i, br, true);
                                emitter.emitOriginal(cursor);
                            } else {
                                dirty[0] = true;
                                if (br.kind() == BetweenActionKind.NOP) {
                                    target.visitInsn(Opcodes.NOP);
                                }
                                finishBetween(i, br, true);
                            }
                        } else {
                            dirty[0] = true;
                            if (br.kind() == BetweenActionKind.NOP) {
                                target.visitInsn(Opcodes.NOP);
                            }
                        }
                        return;
                    }
                }
            }

            // 2. Sequence rules (2-instruction lookahead)
            if (!body.sequenceRules.isEmpty()) {
                if (seqHeld != null) {
                    InstructionView held = seqHeld;
                    seqHeld = null;
                    for (int i = 0; i < body.sequenceRules.size(); i++) {
                        SequenceRule sq = body.sequenceRules.get(i);
                        if (seqPending[i] && sq.second().test(cursor)) {
                            Arrays.fill(seqPending, false);
                            dirty[0] = true;
                            advanceAfterRules();
                            advanceAfterRules();
                            applySequence(sq, held, cursor);
                            if (sq.once()) {
                                seqFired[i] = true;
                            }
                            return;
                        }
                    }
                    releaseHeld(held);
                }
                // Rules can share a first instruction
                // Hold it once until the second selects a rule
                for (int i = 0; i < body.sequenceRules.size(); i++) {
                    seqPending[i] = !seqFired[i] && body.sequenceRules.get(i).first().test(cursor);
                    if (seqPending[i] && seqHeld == null) {
                        seqHeld = cursor.snapshot();
                    }
                }
                if (seqHeld != null) {
                    return;
                }
            }

            dispatchSingle(cursor);
        }

        /**
         * Offers one instruction to every rule that looks at instructions one by one.
         */
        private void dispatchSingle(InstructionView insn) {
            // 3. After rules (anchor -> next / nextMatching)
            // The first match applies, and every rule moves on
            if (!body.afterRules.isEmpty()) {
                boolean applied = false;
                for (int i = 0; i < body.afterRules.size(); i++) {
                    AfterRule ar = body.afterRules.get(i);
                    if (afterArmed[i] && !afterFired[i]) {
                        boolean matches = !applied && ar.target().test(insn);
                        if (ar.immediateNext()) {
                            afterArmed[i] = false;
                        } else if (ar.maxDistance() > 0 && ++afterDist[i] >= ar.maxDistance() && !matches) {
                            afterArmed[i] = false;
                        }
                        if (matches) {
                            afterArmed[i] = false;
                            int idx = afterHits[i]++;
                            if (ar.ordinal() < 0 || idx == ar.ordinal()) {
                                afterMatched[i]++;
                                if (ar.once()) {
                                    afterFired[i] = true;
                                }
                                dirty[0] = true;
                                applySiteAction(ar.action(), insn);
                                applied = true;
                            }
                        }
                    }
                    if (!afterFired[i] && ar.anchor().test(insn)) {
                        afterArmed[i] = true;
                        afterDist[i] = 0;
                    }
                }
                if (applied) {
                    return;
                }
            }

            // 4. Site rules
            if (!body.siteRules.isEmpty()) {
                for (int i = 0; i < body.siteRules.size(); i++) {
                    SiteRule sr = body.siteRules.get(i);
                    if (sr.match().test(insn)) {
                        int idx = siteHits[i]++;
                        if (sr.ordinal() >= 0 && idx != sr.ordinal()) {
                            continue;
                        }
                        if (sr.once() && siteMatched[i] > 0) {
                            continue;
                        }
                        siteMatched[i]++;
                        dirty[0] = true;
                        applySiteAction(sr.action(), insn);
                        return;
                    }
                }
            }

            // 5. Return hooks & return value maps
            if (insn.op().isReturn()) {
                if (!body.returnHooks.isEmpty()) {
                    dirty[0] = true;
                    for (BiConsumer<InstructionView, CodeEmitter> hook : body.returnHooks) {
                        hook.accept(insn, emitter);
                    }
                }
                if (!body.returnMaps.isEmpty() && insn.op().isValueReturn()) {
                    dirty[0] = true;
                    for (MapReturnSpec spec : body.returnMaps) {
                        emitter.invokeStatic(spec.owner(), spec.name(), spec.type());
                    }
                }
            }

            // 6. Custom stateful cursors
            if (!cursors.isEmpty()) {
                dirty[0] = true;
                for (CodeCursor c : cursors) {
                    c.accept(insn, emitter);
                }
                return;
            }

            // Default: emit unchanged
            emitter.emitOriginal(insn);
        }

        private void finishBetween(int i, BetweenRule br, boolean matchedEnd) {
            betweenActive[i] = false;
            List<Object> buf = betweenBuf[i];
            betweenBuf[i] = null;
            if (br.kind() == BetweenActionKind.LIFT && buf != null) {
                if (matchedEnd) {
                    betweenDone[i] = true;
                    dirty[0] = true;
                    List<Object> captured = new ArrayList<>(buf.size());
                    int insnCount = 0;
                    for (Object o : buf) {
                        if (o instanceof InstructionView) {
                            captured.add(o);
                            insnCount++;
                        } else if (o instanceof LabelRef) {
                            captured.add(o);
                        }
                    }
                    CodeCapture capture = br.capture();
                    if (capture != null) {
                        capture.storeInternal(captured, insnCount);
                    }
                    // Keep enclosing try-catch ranges non-empty
                    target.visitInsn(Opcodes.NOP);
                } else {
                    emitter.replay(buf);
                }
            } else if (br.kind() == BetweenActionKind.REPLACE && matchedEnd && br.replacement() != null) {
                betweenDone[i] = true;
                br.replacement().accept(emitter);
            } else if (matchedEnd) {
                betweenDone[i] = true;
            }
        }

        private void applySequence(SequenceRule sq, InstructionView first, InstructionView second) {
            switch (sq.kind()) {
                case REPLACE_BOTH -> {
                    if (sq.firstEmit() != null) {
                        sq.firstEmit().accept(first, emitter);
                    }
                    emitSeqMeta();
                    if (sq.secondEmit() != null) {
                        sq.secondEmit().accept(emitter);
                    }
                }
                case REPLACE_FIRST_OP -> {
                    emitter.instruction(sq.op());
                    emitSeqMeta();
                    emitter.emitOriginal(second);
                }
                case REPLACE_FIRST_INT -> {
                    emitter.pushInt(sq.intValue());
                    emitSeqMeta();
                    emitter.emitOriginal(second);
                }
                case REPLACE_SECOND_OP -> {
                    emitter.emitOriginal(first);
                    emitSeqMeta();
                    emitter.instruction(sq.op());
                }
                case REPLACE_SECOND_INT -> {
                    emitter.emitOriginal(first);
                    emitSeqMeta();
                    emitter.pushInt(sq.intValue());
                }
                case REPLACE_SECOND_EMIT -> {
                    emitter.emitOriginal(first);
                    emitSeqMeta();
                    if (sq.secondInsnEmit() != null) {
                        sq.secondInsnEmit().accept(second, emitter);
                    }
                }
                case REMOVE_BOTH -> emitSeqMeta();
                default -> emitSeqMeta();
            }
        }

        private void applySiteAction(SiteAction action, InstructionView insn) {
            switch (action.kind()) {
                case REPLACE_EMIT -> action.emitter().accept(insn, emitter);
                case REPLACE_OP -> emitter.instruction(action.op());
                case REPLACE_INT -> emitter.pushInt(action.intValue());
                case REPLACE_CONST -> emitter.pushConstant(action.constant());
                case INSERT_BEFORE -> {
                    action.emitter().accept(insn, emitter);
                    emitter.emitOriginal(insn);
                }
                case INSERT_AFTER -> {
                    emitter.emitOriginal(insn);
                    action.emitter().accept(insn, emitter);
                }
                case REMOVE -> { }
                case NOP -> target.visitInsn(Opcodes.NOP);
                case REDIRECT_CALL -> {
                    Op op = action.op();
                    if (op == Op.INVOKESTATIC) {
                        emitter.invokeStatic(action.owner(), action.memberName(), action.methodType(),
                                action.isInterface());
                    } else if (op == Op.INVOKEVIRTUAL) {
                        emitter.invokeVirtual(action.owner(), action.memberName(), action.methodType());
                    } else if (op == Op.INVOKEINTERFACE) {
                        emitter.invokeInterface(action.owner(), action.memberName(), action.methodType());
                    } else {
                        emitter.invokeSpecial(action.owner(), action.memberName(), action.methodType(),
                                action.isInterface());
                    }
                }
                case INVERT_BRANCH -> {
                    Op inverted = insn.op().invertBranch();
                    if (inverted == null || insn.branchTarget() == null) {
                        throw new IllegalStateException("Cannot invert non-conditional branch: " + insn.op());
                    }
                    emitter.jump(inverted, insn.branchTarget());
                }
                case WRAP_TRY_CATCH -> {
                    InstructionView snap = insn.snapshot();
                    emitter.tryCatch(action.exceptionType(), body -> action.emitter().accept(snap, body),
                            action.handlerBody());
                }
                default -> throw new IllegalStateException("Unhandled action kind: " + action.kind());
            }
        }

        private void addSeqMeta(Object item) {
            if (seqMeta == null) {
                seqMeta = new ArrayList<>(4);
            }
            seqMeta.add(item);
        }

        private void emitSeqMeta() {
            if (seqMeta == null || seqMeta.isEmpty()) {
                return;
            }
            for (int i = 0; i < seqMeta.size(); i++) {
                Object item = seqMeta.get(i);
                if (item instanceof Label label) {
                    super.visitLabel(label);
                } else if (item instanceof FrameMeta frame) {
                    super.visitFrame(frame.type(), frame.numLocal(), frame.local(), frame.numStack(), frame.stack());
                } else if (item instanceof LineMeta line) {
                    super.visitLineNumber(line.line(), line.start());
                }
            }
            seqMeta.clear();
        }

        private void flushHeldSequence() {
            if (seqHeld != null) {
                InstructionView held = seqHeld;
                seqHeld = null;
                releaseHeld(held);
            }
        }

        private void releaseHeld(InstructionView held) {
            Arrays.fill(seqPending, false);
            dispatchSingle(held);
            if (seqMeta != null && !seqMeta.isEmpty()) {
                disarmStrictAfterRules();
                emitSeqMeta();
            }
        }

        private void disarmStrictAfterRules() {
            if (!body.afterRules.isEmpty()) {
                for (int i = 0; i < body.afterRules.size(); i++) {
                    AfterRule ar = body.afterRules.get(i);
                    if (ar.strictRaw() && ar.immediateNext()) {
                        afterArmed[i] = false;
                    }
                }
            }
        }

        private void advanceAfterRules() {
            if (!body.afterRules.isEmpty()) {
                for (int i = 0; i < body.afterRules.size(); i++) {
                    AfterRule ar = body.afterRules.get(i);
                    if (afterArmed[i] && !afterFired[i]) {
                        if (ar.immediateNext() || (ar.maxDistance() > 0 && ++afterDist[i] >= ar.maxDistance())) {
                            afterArmed[i] = false;
                        }
                    }
                }
            }
        }

        private boolean keepHeldAcrossMetadata() {
            if (seqHeld == null) {
                disarmStrictAfterRules();
                return false;
            }
            boolean pending = false;
            for (int i = 0; i < body.sequenceRules.size(); i++) {
                if (body.sequenceRules.get(i).strictRaw()) {
                    seqPending[i] = false;
                }
                pending |= seqPending[i];
            }
            if (!pending) {
                flushHeldSequence();
                disarmStrictAfterRules();
                return false;
            }
            return true;
        }

        private void checkMatches(int expected, int matched) {
            if (expected >= 0 && matched != expected) {
                throw new IllegalStateException("Expected " + expected + " matches in " + ownerClass + "."
                                + methodView.name() + methodView.descriptor() + " but found " + matched);
            }
        }

        private record OriginalTryBlock(Label start, Label end, Label handler, @Nullable String type) { }

        private record FrameMeta(int type,
                int numLocal,
                Object @Nullable [] local,
                int numStack,
                Object @Nullable [] stack) { }

        private record LineMeta(int line, Label start) { }

    }

    /**
     * The {@link InstructionView} passed to rules. It is reused, so it is only valid during the ASM callback that set
     * it.
     */
    private static final class AsmInsnView extends InsnCursor {

        // Raw invokeDynamic data for lossless emitOriginal
        private @Nullable Handle indyBootstrap;
        private Object @Nullable [] indyArgs;

        @Override
        public InstructionView snapshot() {
            if (indyBootstrap != null) {
                return new RawIndySnapshot(op, memberName, memberDescriptor, indyBootstrap, indyArgs);
            }
            return super.snapshot();
        }

        @Override
        protected void clear() {
            super.clear();
            indyBootstrap = null;
            indyArgs = null;
        }

        void setSimple(int opcode) {
            clear();
            op = Op.fromBytecode(opcode);
            if (opcode >= 2 && opcode <= 8) {
                intValue = opcode - 3;
                constantValue = intValue;
            } else if (opcode == 9 || opcode == 10) {
                constantValue = (long) (opcode - 9);
            } else if (opcode >= 11 && opcode <= 13) {
                constantValue = (float) (opcode - 11);
            } else if (opcode == 14 || opcode == 15) {
                constantValue = (double) (opcode - 14);
            }
        }

        void setIntInsn(int opcode, int operand) {
            clear();
            op = Op.fromBytecode(opcode);
            intValue = operand;
            if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) {
                constantValue = operand;
            }
        }

        void setVarInsn(int opcode, int varIndex) {
            clear();
            op = Op.fromBytecode(opcode);
            varSlot = varIndex;
        }

        void setTypeInsn(int opcode, String type) {
            clear();
            op = Op.fromBytecode(opcode);
            typeName = type;
        }

        void setFieldInsn(int opcode, String owner, String name, String descriptor) {
            clear();
            op = Op.fromBytecode(opcode);
            this.owner = owner;
            this.memberName = name;
            this.memberDescriptor = descriptor;
        }

        void setMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            clear();
            op = Op.fromBytecode(opcode);
            this.owner = owner;
            this.memberName = name;
            this.memberDescriptor = descriptor;
            this.isInterfaceCall = isInterface;
        }

        void setInvokeDynamic(String name, String descriptor, Handle bsm, Object[] bsmArgs) {
            clear();
            op = Op.INVOKEDYNAMIC;
            this.memberName = name;
            this.memberDescriptor = descriptor;
            this.indyBootstrap = bsm;
            this.indyArgs = bsmArgs;
        }

        void setJumpInsn(int opcode, LabelRef target) {
            clear();
            op = Op.fromBytecode(opcode);
            this.branchTarget = target;
        }

        void setLdc(Object value) {
            clear();
            op = (value instanceof Long || value instanceof Double) ? Op.LDC2_W : Op.LDC;
            if (value instanceof Type t) {
                constantValue = t.getSort() == Type.METHOD
                        ? new Descriptor.MethodTypeConstant(t.getDescriptor())
                        : new Descriptor.ClassConstant(t.getInternalName());
            } else if (value instanceof Integer i) {
                intValue = i;
                constantValue = i;
            } else {
                constantValue = value;
            }
        }

        void setIinc(int varIndex, int inc) {
            clear();
            op = Op.IINC;
            this.varSlot = varIndex;
            this.increment = inc;
        }

        void setMultiANewArray(String descriptor, int dims) {
            clear();
            op = Op.MULTIANEWARRAY;
            this.typeName = descriptor;
            this.intValue = dims;
        }

    }

    private record RawIndySnapshot(Op op, String memberName, String memberDescriptor, Handle bsm, Object[] bsmArgs)
            implements InstructionView {

        @Override
        public @Nullable String owner() {
            return null;
        }

        @Override
        public boolean isInterfaceCall() {
            return false;
        }

        @Override
        public @Nullable Object constantValue() {
            return null;
        }

        @Override
        public int intValue() {
            return 0;
        }

        @Override
        public int varSlot() {
            return -1;
        }

        @Override
        public int increment() {
            return 0;
        }

        @Override
        public @Nullable String typeName() {
            return null;
        }

        @Override
        public @Nullable LabelRef branchTarget() {
            return null;
        }

        @Override
        public InstructionView snapshot() {
            return this;
        }

    }

    private static final class AsmCodeEmitter implements CodeEmitter {

        private final MethodVisitor rawMv;
        private final MethodVisitor mv;
        private final InstructionAdapter constants;
        private final @Nullable LocalVariablesSorter lvs;
        private final boolean isStatic;
        private final String methodType;
        private final boolean allowRawAlloc;

        private final List<TryBlock> tryBlocks = new ArrayList<>();

        private int nextLocal;
        private long allocatedLow;
        private java.util.@Nullable BitSet allocatedHigh;
        private @Nullable Obj2ObjBiMap<LabelRef, Label> labels;

        AsmCodeEmitter(MethodVisitor rawMv, MethodVisitor mv, @Nullable LocalVariablesSorter lvs, int flags,
                String methodType, boolean allowRawAlloc) {
            this.rawMv = rawMv;
            this.mv = mv;
            this.constants = new InstructionAdapter(mv);
            this.lvs = lvs;
            this.isStatic = (flags & Opcodes.ACC_STATIC) != 0;
            this.methodType = methodType;
            this.allowRawAlloc = allowRawAlloc;
            this.nextLocal = Descriptor.totalParameterSlots(methodType, isStatic);
        }

        @Override
        public CodeEmitter pushInt(int value) {
            constants.iconst(value);
            return this;
        }

        @Override
        public CodeEmitter pushLong(long value) {
            constants.lconst(value);
            return this;
        }

        @Override
        public CodeEmitter pushFloat(float value) {
            constants.fconst(value);
            return this;
        }

        @Override
        public CodeEmitter pushDouble(double value) {
            constants.dconst(value);
            return this;
        }

        @Override
        public CodeEmitter pushConstant(Object value) {
            switch (value) {
                case Integer i -> {
                    return pushInt(i);
                }
                case Long l -> {
                    return pushLong(l);
                }
                case Float f -> {
                    return pushFloat(f);
                }
                case Double d -> {
                    return pushDouble(d);
                }
                case Descriptor.ClassConstant cc -> {
                    return pushClass(cc.internalName());
                }
                default -> { }
            }
            mv.visitLdcInsn(toAsmConst(value));
            return this;
        }

        @Override
        public CodeEmitter pushClass(String internalName) {
            mv.visitLdcInsn(toAsmConst(Descriptor.classConstant(internalName)));
            return this;
        }

        @Override
        public CodeEmitter instruction(Op op) {
            mv.visitInsn(op.bytecode());
            return this;
        }

        @Override
        public CodeEmitter bipush(int value) {
            mv.visitIntInsn(Opcodes.BIPUSH, value);
            return this;
        }

        @Override
        public CodeEmitter sipush(int value) {
            mv.visitIntInsn(Opcodes.SIPUSH, value);
            return this;
        }

        @Override
        public CodeEmitter iinc(int slot, int delta) {
            (isAllocated(slot) ? rawMv : mv).visitIincInsn(slot, delta);
            return this;
        }

        @Override
        public CodeEmitter loadLocal(String typeDescriptor, int slot) {
            (isAllocated(slot) ? rawMv : mv).visitVarInsn(Type.getType(Descriptor.type(typeDescriptor))
                            .getOpcode(Opcodes.ILOAD),
                    slot);
            return this;
        }

        @Override
        public CodeEmitter storeLocal(String typeDescriptor, int slot) {
            (isAllocated(slot) ? rawMv : mv).visitVarInsn(Type.getType(Descriptor.type(typeDescriptor))
                            .getOpcode(Opcodes.ISTORE),
                    slot);
            return this;
        }

        @Override
        public CodeEmitter loadParam(int logicalIndex) {
            int slot = Descriptor.parameterSlot(methodType, isStatic, logicalIndex);
            return loadLocal(Descriptor.parameterType(methodType, logicalIndex), slot);
        }

        @Override
        public int allocateLocal(String typeDescriptor) {
            Type t = Type.getType(Descriptor.type(typeDescriptor));
            int slot;
            if (lvs != null) {
                slot = lvs.newLocal(t);
            } else if (allowRawAlloc) {
                slot = nextLocal;
                nextLocal += t.getSize();
            } else {
                throw new IllegalStateException("Cannot allocateLocal inside an existing method under"
                                + " preserveFrames(); remove preserveFrames() or call recomputeFrames()");
            }
            markAllocated(slot);
            return slot;
        }

        @Override
        public CodeEmitter newArray(String componentTypeDescriptor) {
            String desc = Descriptor.type(componentTypeDescriptor);
            if (Descriptor.isPrimitive(desc)) {
                int atype = switch (desc) {
                    case Descriptor.BOOLEAN -> Opcodes.T_BOOLEAN;
                    case Descriptor.CHAR -> Opcodes.T_CHAR;
                    case Descriptor.FLOAT -> Opcodes.T_FLOAT;
                    case Descriptor.DOUBLE -> Opcodes.T_DOUBLE;
                    case Descriptor.BYTE -> Opcodes.T_BYTE;
                    case Descriptor.SHORT -> Opcodes.T_SHORT;
                    case Descriptor.INT -> Opcodes.T_INT;
                    case Descriptor.LONG -> Opcodes.T_LONG;
                    default -> throw new IllegalArgumentException("Bad primitive: " + desc);
                };
                mv.visitIntInsn(Opcodes.NEWARRAY, atype);
            } else {
                mv.visitTypeInsn(Opcodes.ANEWARRAY, Descriptor.internalName(desc));
            }
            return this;
        }

        @Override
        public CodeEmitter arrayLoad(String componentTypeDescriptor) {
            mv.visitInsn(Type.getType(Descriptor.type(componentTypeDescriptor)).getOpcode(Opcodes.IALOAD));
            return this;
        }

        @Override
        public CodeEmitter arrayStore(String componentTypeDescriptor) {
            mv.visitInsn(Type.getType(Descriptor.type(componentTypeDescriptor)).getOpcode(Opcodes.IASTORE));
            return this;
        }

        @Override
        public CodeEmitter newObject(String internalName) {
            mv.visitTypeInsn(Opcodes.NEW, Descriptor.internalName(internalName));
            return this;
        }

        @Override
        public CodeEmitter checkCast(String internalName) {
            mv.visitTypeInsn(Opcodes.CHECKCAST, Descriptor.internalName(internalName));
            return this;
        }

        @Override
        public CodeEmitter instanceOf(String internalName) {
            mv.visitTypeInsn(Opcodes.INSTANCEOF, Descriptor.internalName(internalName));
            return this;
        }

        @Override
        public CodeEmitter getStatic(String owner, String name, String descriptor) {
            mv.visitFieldInsn(Opcodes.GETSTATIC, Descriptor.internalName(owner), name, Descriptor.type(descriptor));
            return this;
        }

        @Override
        public CodeEmitter putStatic(String owner, String name, String descriptor) {
            mv.visitFieldInsn(Opcodes.PUTSTATIC, Descriptor.internalName(owner), name, Descriptor.type(descriptor));
            return this;
        }

        @Override
        public CodeEmitter getField(String owner, String name, String descriptor) {
            mv.visitFieldInsn(Opcodes.GETFIELD, Descriptor.internalName(owner), name, Descriptor.type(descriptor));
            return this;
        }

        @Override
        public CodeEmitter putField(String owner, String name, String descriptor) {
            mv.visitFieldInsn(Opcodes.PUTFIELD, Descriptor.internalName(owner), name, Descriptor.type(descriptor));
            return this;
        }

        @Override
        public CodeEmitter invokeStatic(String owner, String name, String descriptor, boolean isInterface) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, Descriptor.internalName(owner), name, descriptor, isInterface);
            return this;
        }

        @Override
        public CodeEmitter invokeVirtual(String owner, String name, String descriptor) {
            mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, Descriptor.internalName(owner), name, descriptor, false);
            return this;
        }

        @Override
        public CodeEmitter invokeInterface(String owner, String name, String descriptor) {
            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, Descriptor.internalName(owner), name, descriptor, true);
            return this;
        }

        @Override
        public CodeEmitter invokeSpecial(String owner, String name, String descriptor, boolean isInterface) {
            mv.visitMethodInsn(Opcodes.INVOKESPECIAL, Descriptor.internalName(owner), name, descriptor, isInterface);
            return this;
        }

        @Override
        public CodeEmitter invokeDynamic(String name, String descriptor, Descriptor.MethodHandle bootstrap,
                Object... bootstrapArgs) {
            Object[] args = new Object[bootstrapArgs.length];
            for (int i = 0; i < bootstrapArgs.length; i++) {
                args[i] = toAsmConst(bootstrapArgs[i]);
            }
            mv.visitInvokeDynamicInsn(name, descriptor, toHandle(bootstrap), args);
            return this;
        }

        @Override
        public CodeEmitter returnValue(String typeDescriptor) {
            mv.visitInsn(Type.getType(Descriptor.type(typeDescriptor)).getOpcode(Opcodes.IRETURN));
            return this;
        }

        @Override
        public LabelRef newLabel() {
            LabelRef ref = new LabelRef();
            labels().put(ref, new Label());
            return ref;
        }

        @Override
        public CodeEmitter bind(LabelRef label) {
            mv.visitLabel(asmLabel(label));
            return this;
        }

        @Override
        public CodeEmitter jump(Op branchOp, LabelRef target) {
            mv.visitJumpInsn(branchOp.bytecode(), asmLabel(target));
            return this;
        }

        @Override
        public CodeEmitter tryCatch(@Nullable String exceptionInternalName, Consumer<CodeEmitter> tryBody,
                Consumer<CodeEmitter> handlerBody) {
            Label start = new Label();
            Label end = new Label();
            Label handler = new Label();
            Label after = new Label();
            mv.visitLabel(start);
            tryBody.accept(this);
            mv.visitJumpInsn(Opcodes.GOTO, after);
            mv.visitLabel(end);
            mv.visitLabel(handler);
            handlerBody.accept(this);
            mv.visitLabel(after);
            tryBlocks.add(new TryBlock(start, end, handler,
                    exceptionInternalName == null ? null : Descriptor.internalName(exceptionInternalName)));
            return this;
        }

        @Override
        public CodeEmitter emitOriginal(InstructionView insn) {
            if (insn instanceof RawIndySnapshot indy) {
                mv.visitInvokeDynamicInsn(indy.memberName(), indy.memberDescriptor(), indy.bsm(), indy.bsmArgs());
                return this;
            }
            if (insn instanceof AsmInsnView av && av.indyBootstrap != null) {
                mv.visitInvokeDynamicInsn(av.memberName, av.memberDescriptor, av.indyBootstrap, av.indyArgs);
                return this;
            }
            Op op = insn.op();
            int code = op.bytecode();
            if (op.isInvoke()) {
                mv.visitMethodInsn(code, insn.owner(), insn.memberName(), insn.memberDescriptor(),
                        insn.isInterfaceCall());
            } else if (op.isField()) {
                mv.visitFieldInsn(code, insn.owner(), insn.memberName(), insn.memberDescriptor());
            } else if (op == Op.LDC || op == Op.LDC_W || op == Op.LDC2_W) {
                mv.visitLdcInsn(toAsmConst(insn.constantValue()));
            } else if (op == Op.BIPUSH || op == Op.SIPUSH || op == Op.NEWARRAY) {
                mv.visitIntInsn(code, insn.intValue());
            } else if (op == Op.IINC) {
                mv.visitIincInsn(insn.varSlot(), insn.increment());
            } else if (op.isLoad() || op.isStore() || op == Op.RET) {
                if (code >= 26 && code <= 45) {
                    int rel = code - 26;
                    mv.visitVarInsn(Opcodes.ILOAD + (rel >> 2), rel & 3);
                } else if (code >= 59 && code <= 78) {
                    int rel = code - 59;
                    mv.visitVarInsn(Opcodes.ISTORE + (rel >> 2), rel & 3);
                } else {
                    mv.visitVarInsn(code, insn.varSlot());
                }
            } else if (op == Op.NEW || op == Op.ANEWARRAY || op == Op.CHECKCAST || op == Op.INSTANCEOF) {
                mv.visitTypeInsn(code, insn.typeName());
            } else if (op == Op.MULTIANEWARRAY) {
                mv.visitMultiANewArrayInsn(insn.typeName(), insn.intValue());
            } else if (op.isBranch()) {
                mv.visitJumpInsn(code, asmLabel(insn.branchTarget()));
            } else {
                mv.visitInsn(code);
            }
            return this;
        }

        @Override
        public CodeEmitter emitCapture(CodeCapture capture) {
            if (capture.storageInternal() instanceof List<?> list) {
                replay(list);
            }
            return this;
        }

        LabelRef refFor(Label label) {
            return labels().inverse().computeIfAbsent(label, _ -> new LabelRef());
        }

        void finishTryCatches() {
            for (TryBlock tb : tryBlocks) {
                mv.visitTryCatchBlock(tb.start, tb.end, tb.handler, tb.type);
            }
            tryBlocks.clear();
        }

        private boolean isAllocated(int slot) {
            if (slot < 0) {
                return false;
            }
            if (slot < 64) {
                return (allocatedLow & (1L << slot)) != 0;
            }
            return allocatedHigh != null && allocatedHigh.get(slot);
        }

        private void markAllocated(int slot) {
            if (slot < 64) {
                allocatedLow |= (1L << slot);
            } else {
                BitSet bits = allocatedHigh;
                if (bits == null) {
                    allocatedHigh = bits = new BitSet();
                }
                bits.set(slot);
            }
        }

        private Obj2ObjBiMap<LabelRef, Label> labels() {
            Obj2ObjBiMap<LabelRef, Label> map = labels;
            if (map == null) {
                labels = map = Obj2ObjBiMap.create();
            }
            return map;
        }

        private Label asmLabel(LabelRef ref) {
            return labels().computeIfAbsent(ref, _ -> new Label());
        }

        private void replay(List<?> items) {
            for (Object item : items) {
                if (item instanceof LabelRef ref) {
                    bind(ref);
                } else if (item instanceof InstructionView insn) {
                    emitOriginal(insn);
                }
            }
        }

        private record TryBlock(Label start, Label end, Label handler, @Nullable String type) { }

    }

}
