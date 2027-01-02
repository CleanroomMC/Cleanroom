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

import com.cleanroommc.cleanroom.boot.transform.AnnotationEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassView;
import com.cleanroommc.cleanroom.boot.transform.CodeCapture;
import com.cleanroommc.cleanroom.boot.transform.CodeCursor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.FieldEditor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.transform.MemberView;
import com.cleanroommc.cleanroom.boot.transform.MethodEditor;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.boot.transform.RemapEditor;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedAnnotation;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedField;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AddedMethod;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AfterRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AnnotationRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.BetweenActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.BetweenRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.DelegateSpec;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.FieldRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.FieldSelector;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.FrameMode;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MapReturnSpec;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MemberPolicy;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodRemoval;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodSelector;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.RemapRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SequenceActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SequenceRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteAction;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteActionKind;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.SiteRule;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Reusable {@link ClassEditor} implementation that records transformation rules into flat lists and compiles
 * them into an immutable {@link CompiledPlan} with backend, frame-mode, and pool-filter analysis.
 */
public final class PlanRecorder implements ClassEditor {

    private static final ThreadLocal<PlanRecorder> THREAD_LOCAL = ThreadLocal.withInitial(PlanRecorder::new);

    private final List<String> addedInterfaces = new ArrayList<>(2);
    private final List<String> removedInterfaces = new ArrayList<>(2);
    private final List<String[]> replacedInterfaces = new ArrayList<>(2);

    private final List<AddedField> addedFields = new ArrayList<>(2);
    private final List<Predicate<MemberView.FieldView>> removedFields = new ArrayList<>(2);
    private final List<MutableFieldRule> fieldRules = new ArrayList<>(2);
    private final List<AddedMethod> addedMethods = new ArrayList<>(2);
    private final List<MethodRemoval> removedMethods = new ArrayList<>(2);
    private final List<MutableMethodRule> methodRules = new ArrayList<>(4);

    private byte @Nullable [] currentBytes;
    private @Nullable Supplier<byte[]> flushView;
    private @Nullable ClassView cachedView;
    private boolean viewRequested;
    private boolean inUse;
    private int classFlagsAdd;
    private int classFlagsRemove;
    private @Nullable String newSuperclass;

    private @Nullable MutableAnnotationRule classAnnotations;
    private @Nullable MutableRemapRule remap;

    private boolean forceMaxs;
    private boolean forceFrames;
    private boolean preserveFrames;

    public static PlanRecorder borrow(byte[] bytes) {
        return borrow(bytes, null);
    }

    public static PlanRecorder borrow(byte[] bytes, @Nullable Supplier<byte[]> flushView) {
        PlanRecorder recorder = THREAD_LOCAL.get();
        if (recorder.inUse) {
            recorder = new PlanRecorder();
        }
        recorder.inUse = true;
        recorder.reset(bytes, flushView);
        return recorder;
    }

    private static AnnotationRule annotationRule(Consumer<AnnotationEditor> edit) {
        MutableAnnotationRule rule = new MutableAnnotationRule();
        edit.accept(rule);
        return rule.freeze();
    }

    private static void requireNonBlank(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
    }

    private static void validateReplaceOp(SiteAction action) {
        if (action.kind() == SiteActionKind.REPLACE_OP) {
            Op op = action.op();
            if (op == null) {
                throw new IllegalArgumentException("replaceWithOp requires a non-null Op");
            }
            if (op.isSwitch() || op == Op.WIDE || op.isBranch()) {
                throw new IllegalArgumentException("replaceWithOp cannot emit '" + op
                                + "' (requires jump target or variable operands)");
            }
        }
    }

    private static FrameMode actionFrameMode(SiteAction action) {
        return switch (action.kind()) {
            case NOP, INVERT_BRANCH -> FrameMode.NONE;
            case REPLACE_OP ->
                    action.op() != null
                            && (action.op().isIntConstant()
                                    || action.op() == Op.ACONST_NULL
                                    || action.op() == Op.NOP
                                    || action.op().isConditionalBranch())
                            ? FrameMode.NONE
                            : FrameMode.COMPUTE_MAXS;
            case REPLACE_INT, REPLACE_CONST -> FrameMode.NONE;
            case REDIRECT_CALL -> FrameMode.COMPUTE_MAXS;
            case REPLACE_EMIT, INSERT_BEFORE, INSERT_AFTER, REMOVE, WRAP_TRY_CATCH -> FrameMode.COMPUTE_FRAMES;
        };
    }

    private static FrameMode worsen(FrameMode a, FrameMode b) {
        return b.ordinal() > a.ordinal() ? b : a;
    }

    private static boolean isTier0Site(InstructionMatch match, SiteAction action) {
        Op exactOp = InstructionMatch.exactOpcodeOrNull(match);
        String exactStr = InstructionMatch.exactStringConstantOrNull(match);
        return switch (action.kind()) {
            case INVERT_BRANCH -> exactOp != null && exactOp.isConditionalBranch();
            case NOP -> exactOp != null && exactOp.size() == 1;
            case REPLACE_OP -> exactOp != null && action.op() != null && exactOp.isSameWidthAs(action.op());
            case REPLACE_INT -> {
                if (exactOp == Op.BIPUSH) {
                    yield action.intValue() >= Byte.MIN_VALUE && action.intValue() <= Byte.MAX_VALUE;
                }
                if (exactOp == Op.SIPUSH) {
                    yield action.intValue() >= Short.MIN_VALUE && action.intValue() <= Short.MAX_VALUE;
                }
                yield exactOp != null && exactOp.size() == 1 && action.intValue() >= -1 && action.intValue() <= 5;
            }
            case REPLACE_CONST -> exactStr != null && action.constant() instanceof String;
            default -> false;
        };
    }

    /**
     * Whether the bytes of a method can hold {@code op} in one form only. ASM reports the short and wide forms of
     * the others as one opcode.
     */
    private static boolean hasOneEncoding(Op op) {
        return switch (op) {
            case ILOAD, LLOAD, FLOAD, DLOAD, ALOAD, ISTORE, LSTORE, FSTORE, DSTORE, ASTORE, IINC, RET, LDC, GOTO, JSR ->
                    false;
            default -> true;
        };
    }

    private static boolean isTier0Match(InstructionMatch match) {
        Op op = InstructionMatch.exactOpcodeOrNull(match);
        return op == null || hasOneEncoding(op);
    }

    private static int bodyRules(MethodRule rule) {
        return rule.siteRules().size() + rule.afterRules().size() + rule.sequenceRules().size();
    }

    private static boolean disjoint(MethodSelector a, MethodSelector b) {
        if (a.exactName() == null || b.exactName() == null) {
            return false;
        }
        return !a.exactName().equals(b.exactName())
                || a.exactDescriptor() != null
                        && b.exactDescriptor() != null
                        && !a.exactDescriptor().equals(b.exactDescriptor());
    }

    /**
     * Whether no method can get more than one body rule. {@link SurgicalPatcher} runs rules one after another over
     * the bytes it patches, while {@link AsmBackend} offers each original instruction to all of them at once.
     */
    private static boolean oneBodyRulePerMethod(List<MethodRule> methods) {
        for (int i = 0; i < methods.size(); i++) {
            MethodRule rule = methods.get(i);
            int count = bodyRules(rule);
            if (count > 1) {
                return false;
            }
            for (int j = 0; count == 1 && j < i; j++) {
                MethodRule other = methods.get(j);
                if (bodyRules(other) > 0 && !disjoint(rule.selector(), other.selector())) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Passes any class that one of the rule's matchers could hit, or {@code null} if one of them is opaque or must
     * report that it hit nothing.
     */
    private static @Nullable CompiledPoolFilter siteFilter(MethodRule rule) {
        List<InstructionMatch> anyOf = new ArrayList<>();
        for (SiteRule site : rule.siteRules()) {
            if (site.expectCount() >= 0) {
                return null;
            }
            anyOf.add(site.match());
        }
        for (AfterRule after : rule.afterRules()) {
            if (after.expectCount() >= 0) {
                return null;
            }
            anyOf.add(after.anchor());
        }
        for (BetweenRule between : rule.betweenRules()) {
            anyOf.add(between.start());
        }
        CompiledPoolFilter filter = CompiledPoolFilter.NONE;
        for (InstructionMatch match : anyOf) {
            PoolFilter implied = InstructionMatch.impliedPoolFilter(match);
            if (implied == null) {
                return null;
            }
            filter = CompiledPoolFilter.or(filter, implied.unwrap());
        }
        for (SequenceRule sequence : rule.sequenceRules()) {
            PoolFilter first = InstructionMatch.impliedPoolFilter(sequence.first());
            PoolFilter second = InstructionMatch.impliedPoolFilter(sequence.second());
            if (first == null && second == null) {
                return null;
            }
            filter = CompiledPoolFilter.or(filter,
                    first == null
                            ? second.unwrap()
                            : second == null
                                    ? first.unwrap()
                                    : CompiledPoolFilter.and(first.unwrap(), second.unwrap()));
        }
        return filter;
    }

    public void release() {
        inUse = false;
        reset(null, null);
    }

    public void reset(byte @Nullable [] bytes) {
        reset(bytes, null);
    }

    public void reset(byte @Nullable [] bytes, @Nullable Supplier<byte[]> flushView) {
        currentBytes = bytes;
        this.flushView = flushView;
        cachedView = null;
        viewRequested = false;
        classFlagsAdd = 0;
        classFlagsRemove = 0;
        newSuperclass = null;
        addedInterfaces.clear();
        removedInterfaces.clear();
        replacedInterfaces.clear();
        classAnnotations = null;
        remap = null;
        addedFields.clear();
        removedFields.clear();
        fieldRules.clear();
        addedMethods.clear();
        removedMethods.clear();
        methodRules.clear();
        forceMaxs = false;
        forceFrames = false;
        preserveFrames = false;
    }

    public boolean viewRequested() {
        return viewRequested;
    }

    public boolean isEmpty() {
        return classFlagsAdd == 0
                && classFlagsRemove == 0
                && newSuperclass == null
                && addedInterfaces.isEmpty()
                && removedInterfaces.isEmpty()
                && replacedInterfaces.isEmpty()
                && classAnnotations == null
                && remap == null
                && addedFields.isEmpty()
                && removedFields.isEmpty()
                && fieldRules.isEmpty()
                && addedMethods.isEmpty()
                && removedMethods.isEmpty()
                && methodRules.isEmpty()
                && !forceMaxs
                && !forceFrames;
    }

    @Override
    public ClassView view() {
        viewRequested = true;
        ClassView v = cachedView;
        if (v == null) {
            if (flushView != null) {
                Supplier<byte[]> flush = flushView;
                flushView = null;
                currentBytes = flush.get();
            }
            if (currentBytes == null) {
                throw new IllegalStateException("ClassView is unavailable while building a static TransformPlan");
            }
            cachedView = v = ClassView.of(currentBytes);
        }
        return v;
    }

    @Override
    public ClassEditor addFlags(int flags) {
        classFlagsAdd |= flags;
        classFlagsRemove &= ~flags;
        return this;
    }

    @Override
    public ClassEditor removeFlags(int flags) {
        classFlagsRemove |= flags;
        classFlagsAdd &= ~flags;
        return this;
    }

    @Override
    public ClassEditor superclass(String internalName) {
        this.newSuperclass = Descriptor.internalName(internalName);
        return this;
    }

    @Override
    public ClassEditor addInterface(String internalName) {
        String internal = Descriptor.internalName(internalName);
        if (!addedInterfaces.contains(internal)) {
            addedInterfaces.add(internal);
        }
        removedInterfaces.remove(internal);
        return this;
    }

    @Override
    public ClassEditor removeInterface(String internalName) {
        String internal = Descriptor.internalName(internalName);
        if (!removedInterfaces.contains(internal)) {
            removedInterfaces.add(internal);
        }
        addedInterfaces.remove(internal);
        return this;
    }

    @Override
    public ClassEditor replaceInterface(String oldInternalName, String newInternalName) {
        replacedInterfaces.add(new String[] {
                        Descriptor.internalName(oldInternalName), Descriptor.internalName(newInternalName)
                });
        return this;
    }

    @Override
    public ClassEditor annotations(Consumer<AnnotationEditor> edit) {
        if (classAnnotations == null) {
            classAnnotations = new MutableAnnotationRule();
        }
        edit.accept(classAnnotations);
        return this;
    }

    @Override
    public ClassEditor recomputeMaxs() {
        forceMaxs = true;
        return this;
    }

    @Override
    public ClassEditor recomputeFrames() {
        forceFrames = true;
        return this;
    }

    @Override
    public ClassEditor preserveFrames() {
        preserveFrames = true;
        return this;
    }

    @Override
    public ClassEditor remap(Consumer<RemapEditor> edit) {
        if (remap == null) {
            remap = new MutableRemapRule();
        }
        edit.accept(remap);
        return this;
    }

    @Override
    public FieldEditor field(String name) {
        MutableFieldRule rule = new MutableFieldRule(new FieldSelector(name, null, null));
        fieldRules.add(rule);
        return rule;
    }

    @Override
    public FieldEditor field(String name, String descriptor) {
        MutableFieldRule rule = new MutableFieldRule(new FieldSelector(name, Descriptor.type(descriptor), null));
        fieldRules.add(rule);
        return rule;
    }

    @Override
    public FieldEditor fields(Predicate<MemberView.FieldView> predicate) {
        MutableFieldRule rule = new MutableFieldRule(new FieldSelector(null, null, Objects.requireNonNull(predicate)));
        fieldRules.add(rule);
        return rule;
    }

    @Override
    public ClassEditor addField(String name, String descriptor, int flags) {
        return added(MemberPolicy.ADD_STRICT, name, descriptor, flags, null);
    }

    @Override
    public ClassEditor addFieldIfAbsent(String name, String descriptor, int flags) {
        return added(MemberPolicy.ADD_IF_ABSENT, name, descriptor, flags, null);
    }

    @Override
    public ClassEditor replaceField(String name, String descriptor, int flags) {
        return added(MemberPolicy.REPLACE_STRICT, name, descriptor, flags, descriptor);
    }

    @Override
    public ClassEditor replaceField(String name, String oldDescriptor, String newDescriptor, int flags) {
        return added(MemberPolicy.REPLACE_STRICT, name, newDescriptor, flags, Objects.requireNonNull(oldDescriptor,
                        "oldDescriptor"));
    }

    @Override
    public ClassEditor putField(String name, String descriptor, int flags) {
        return added(MemberPolicy.PUT, name, descriptor, flags, null);
    }

    @Override
    public ClassEditor removeField(String name) {
        removedFields.add(f -> f.name().equals(name));
        return this;
    }

    @Override
    public ClassEditor removeField(String name, String descriptor) {
        String desc = Descriptor.type(descriptor);
        removedFields.add(f -> f.name().equals(name) && f.descriptor().equals(desc));
        return this;
    }

    @Override
    public ClassEditor removeFields(Predicate<MemberView.FieldView> predicate) {
        removedFields.add(Objects.requireNonNull(predicate));
        return this;
    }

    @Override
    public MethodEditor method(String name, String descriptor) {
        MutableMethodRule rule = new MutableMethodRule(new MethodSelector(name, descriptor, null, null, false));
        methodRules.add(rule);
        return rule;
    }

    @Override
    public MethodEditor methodsNamed(String... names) {
        MethodSelector selector = names.length == 1
                ? new MethodSelector(names[0], null, null, null, false)
                : new MethodSelector(null, null, Set.of(names), null, false);
        MutableMethodRule rule = new MutableMethodRule(selector);
        methodRules.add(rule);
        return rule;
    }

    @Override
    public MethodEditor constructor(String descriptor) {
        return method(Descriptor.INIT, descriptor);
    }

    @Override
    public MethodEditor constructors() {
        return methodsNamed(Descriptor.INIT);
    }

    @Override
    public MethodEditor staticInitializer() {
        return method(Descriptor.CLINIT, Descriptor.VOID_METHOD);
    }

    @Override
    public MethodEditor methods(Predicate<MemberView.MethodView> predicate) {
        MutableMethodRule rule = new MutableMethodRule(new MethodSelector(null, null, null,
                Objects.requireNonNull(predicate), false));
        methodRules.add(rule);
        return rule;
    }

    @Override
    public MethodEditor allMethods() {
        MutableMethodRule rule = new MutableMethodRule(new MethodSelector(null, null, null, null, true));
        methodRules.add(rule);
        return rule;
    }

    @Override
    public ClassEditor addMethod(String name, String descriptor, int flags, Consumer<CodeEmitter> body) {
        return added(MemberPolicy.ADD_STRICT, name, descriptor, flags, null, null, body);
    }

    @Override
    public ClassEditor addMethod(String name, String descriptor, int flags, Consumer<AnnotationEditor> annotations,
            Consumer<CodeEmitter> body) {
        return added(MemberPolicy.ADD_STRICT, name, descriptor, flags, null, annotationRule(annotations), body);
    }

    @Override
    public ClassEditor addMethodIfAbsent(String name, String descriptor, int flags, Consumer<CodeEmitter> body) {
        return added(MemberPolicy.ADD_IF_ABSENT, name, descriptor, flags, null, null, body);
    }

    @Override
    public ClassEditor addMethodIfNameAbsent(String name, String descriptor, int flags, Consumer<CodeEmitter> body) {
        return added(MemberPolicy.ADD_IF_NAME_ABSENT, name, descriptor, flags, null, null, body);
    }

    @Override
    public ClassEditor addMethodIfCaptured(CodeCapture capture, String name, String descriptor, int flags,
            Consumer<CodeEmitter> body) {
        return added(MemberPolicy.ADD_STRICT, name, descriptor, flags, Objects.requireNonNull(capture, "capture"), null,
                body);
    }

    @Override
    public ClassEditor replaceMethod(String name, String descriptor, int flags, Consumer<CodeEmitter> body) {
        return added(MemberPolicy.REPLACE_STRICT, name, descriptor, flags, null, null, body);
    }

    @Override
    public ClassEditor replaceMethod(String name, String descriptor, int flags, Consumer<AnnotationEditor> annotations,
            Consumer<CodeEmitter> body) {
        return added(MemberPolicy.REPLACE_STRICT, name, descriptor, flags, null, annotationRule(annotations), body);
    }

    @Override
    public ClassEditor putMethod(String name, String descriptor, int flags, Consumer<CodeEmitter> body) {
        return added(MemberPolicy.PUT, name, descriptor, flags, null, null, body);
    }

    @Override
    public ClassEditor putMethod(String name, String descriptor, int flags, Consumer<AnnotationEditor> annotations,
            Consumer<CodeEmitter> body) {
        return added(MemberPolicy.PUT, name, descriptor, flags, null, annotationRule(annotations), body);
    }

    @Override
    public ClassEditor removeMethod(String name, String descriptor) {
        removedMethods.add(new MethodRemoval(name, descriptor, null));
        return this;
    }

    @Override
    public ClassEditor removeMethods(Predicate<MemberView.MethodView> predicate) {
        removedMethods.add(new MethodRemoval(null, null, Objects.requireNonNull(predicate)));
        return this;
    }

    public CompiledPlan compile() {
        if (isEmpty()) {
            return CompiledPlan.EMPTY;
        }
        AnnotationRule classRule = classAnnotations == null ? null : classAnnotations.freeze();
        RemapRule remapRule = remap == null ? null : remap.freeze();
        List<FieldRule> compiledFields = new ArrayList<>(fieldRules.size());
        for (MutableFieldRule rule : fieldRules) {
            compiledFields.add(rule.freeze());
        }
        List<MethodRule> compiledMethods = new ArrayList<>(methodRules.size());
        for (MutableMethodRule rule : methodRules) {
            compiledMethods.add(rule.freeze());
        }
        validatePlan(compiledFields, compiledMethods);

        return new CompiledPlan(classFlagsAdd, classFlagsRemove, newSuperclass,
                addedInterfaces.isEmpty() ? List.of() : List.copyOf(addedInterfaces),
                removedInterfaces.isEmpty() ? List.of() : List.copyOf(removedInterfaces),
                replacedInterfaces.isEmpty() ? List.of() : List.copyOf(replacedInterfaces), classRule, remapRule,
                addedFields.isEmpty() ? List.of() : List.copyOf(addedFields),
                removedFields.isEmpty() ? List.of() : List.copyOf(removedFields),
                compiledFields.isEmpty() ? List.of() : List.copyOf(compiledFields),
                addedMethods.isEmpty() ? List.of() : List.copyOf(addedMethods),
                removedMethods.isEmpty() ? List.of() : List.copyOf(removedMethods),
                compiledMethods.isEmpty() ? List.of() : List.copyOf(compiledMethods), forceMaxs, forceFrames,
                preserveFrames, isSurgical(compiledFields, compiledMethods), isMemberOnly(compiledMethods),
                analyzeFrameMode(compiledMethods), inferPoolFilter(compiledFields, compiledMethods));
    }

    private ClassEditor added(MemberPolicy policy, String name, String descriptor, int flags,
            @Nullable String oldDescriptor) {
        requireNonBlank(name, "field name");
        addedFields.add(new AddedField(name, Descriptor.type(Objects.requireNonNull(descriptor, "descriptor")), flags,
                policy, oldDescriptor == null ? null : Descriptor.type(oldDescriptor)));
        return this;
    }

    private ClassEditor added(MemberPolicy policy, String name, String descriptor, int flags,
            @Nullable CodeCapture capture, @Nullable AnnotationRule annotations, Consumer<CodeEmitter> body) {
        requireNonBlank(name, "method name");
        addedMethods.add(new AddedMethod(name, Objects.requireNonNull(descriptor, "descriptor"), flags, policy, capture,
                annotations, Objects.requireNonNull(body, "body")));
        return this;
    }

    private void validatePlan(List<FieldRule> compiledFields, List<MethodRule> compiledMethods) {
        ObjSet<String> fieldKeys = ObjSet.create();
        for (AddedField af : addedFields) {
            String key = af.matchKey();
            if (!fieldKeys.add(key)) {
                throw new IllegalArgumentException("Duplicate field edit for '" + key
                                + "' within the same TransformPlan");
            }
        }
        ObjSet<String> methodKeys = ObjSet.create();
        for (AddedMethod am : addedMethods) {
            if (am.requireCapture() != null) {
                continue;
            }
            String key = am.name() + am.type();
            if (!methodKeys.add(key)) {
                throw new IllegalArgumentException("Duplicate method edit for '" + key
                                + "' within the same TransformPlan");
            }
        }
        for (FieldRule fr : compiledFields) {
            if (fr.newType() != null && fr.remove()) {
                throw new IllegalArgumentException("Field rule cannot both changeType and remove");
            }
        }
        for (MethodRule mr : compiledMethods) {
            for (SiteRule sr : mr.siteRules()) {
                validateReplaceOp(sr.action());
            }
            for (AfterRule ar : mr.afterRules()) {
                validateReplaceOp(ar.action());
            }
        }
    }

    private FrameMode analyzeFrameMode(List<MethodRule> methods) {
        if (forceFrames) {
            return FrameMode.COMPUTE_FRAMES;
        }
        FrameMode mode = forceMaxs ? FrameMode.COMPUTE_MAXS : FrameMode.NONE;
        if (!addedMethods.isEmpty()) {
            mode = preserveFrames ? FrameMode.COMPUTE_MAXS : FrameMode.COMPUTE_FRAMES;
        }
        for (MethodRule r : methods) {
            if (r.recomputeFrames()) {
                return FrameMode.COMPUTE_FRAMES;
            }
            if (r.recomputeMaxs() && mode == FrameMode.NONE) {
                mode = FrameMode.COMPUTE_MAXS;
            }
            if (preserveFrames) {
                continue;
            }
            if (r.replaceBody() != null
                    || !r.entryHooks().isEmpty()
                    || !r.returnHooks().isEmpty()
                    || !r.returnMaps().isEmpty()
                    || !r.cursors().isEmpty()
                    || !r.betweenRules().isEmpty()) {
                // Conservative: arbitrary emitters, entry/return hooks, and region edits can change stack/frames
                return FrameMode.COMPUTE_FRAMES;
            }
            if (r.delegate() != null && mode == FrameMode.NONE) {
                mode = FrameMode.COMPUTE_MAXS;
            }
            for (SiteRule sr : r.siteRules()) {
                mode = worsen(mode, actionFrameMode(sr.action()));
            }
            for (AfterRule ar : r.afterRules()) {
                mode = worsen(mode, actionFrameMode(ar.action()));
            }
            for (SequenceRule sq : r.sequenceRules()) {
                FrameMode sm = switch (sq.kind()) {
                    case REPLACE_FIRST_OP, REPLACE_SECOND_OP -> {
                        Op op = sq.op();
                        yield op != null && (op.isConstant() || op.isConditionalBranch())
                                ? FrameMode.NONE
                                : FrameMode.COMPUTE_MAXS;
                    }
                    case REPLACE_FIRST_INT, REPLACE_SECOND_INT -> FrameMode.NONE;
                    default -> FrameMode.COMPUTE_FRAMES;
                };
                mode = worsen(mode, sm);
            }
        }
        return mode;
    }

    /**
     * Whether every edit removes or changes a member and leaves code alone.
     */
    private boolean isMemberOnly(List<MethodRule> methods) {
        if (classFlagsAdd != 0
                || classFlagsRemove != 0
                || newSuperclass != null
                || !addedInterfaces.isEmpty()
                || !removedInterfaces.isEmpty()
                || !replacedInterfaces.isEmpty()
                || classAnnotations != null
                || remap != null
                || !addedFields.isEmpty()
                || !addedMethods.isEmpty()
                || forceMaxs
                || forceFrames) {
            return false;
        }
        for (MethodRule rule : methods) {
            if (rule.hasBodyEdits() || rule.newDescriptor() != null || rule.recomputeMaxs() || rule.recomputeFrames()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether {@link SurgicalPatcher} can express every edit of this plan.
     */
    private boolean isSurgical(List<FieldRule> fields, List<MethodRule> methods) {
        if (newSuperclass != null
                || !addedInterfaces.isEmpty()
                || !removedInterfaces.isEmpty()
                || !replacedInterfaces.isEmpty()
                || classAnnotations != null
                || remap != null
                || !addedFields.isEmpty()
                || !removedFields.isEmpty()
                || !addedMethods.isEmpty()
                || !removedMethods.isEmpty()
                || forceMaxs
                || forceFrames
                || !oneBodyRulePerMethod(methods)) {
            return false;
        }
        for (FieldRule fr : fields) {
            if (fr.remove() || fr.newType() != null || fr.annotations() != null || fr.selector().predicate() != null) {
                return false;
            }
        }
        for (MethodRule mr : methods) {
            if (mr.selector().predicate() != null
                    || mr.newDescriptor() != null
                    || mr.annotations() != null
                    || mr.recomputeMaxs()
                    || mr.recomputeFrames()
                    || mr.replaceBody() != null
                    || mr.delegate() != null
                    || !mr.entryHooks().isEmpty()
                    || !mr.returnHooks().isEmpty()
                    || !mr.returnMaps().isEmpty()
                    || !mr.betweenRules().isEmpty()
                    || !mr.cursors().isEmpty()) {
                return false;
            }
            for (SiteRule sr : mr.siteRules()) {
                if (sr.expectCount() >= 0 || !isTier0Match(sr.match()) || !isTier0Site(sr.match(), sr.action())) {
                    return false;
                }
            }
            for (AfterRule ar : mr.afterRules()) {
                if (ar.expectCount() >= 0 || !ar.immediateNext() || ar.strictRaw()) {
                    return false;
                }
                if (InstructionMatch.exactStringConstantOrNull(ar.anchor()) == null
                        && InstructionMatch.exactOpcodeOrNull(ar.anchor()) == null
                        && InstructionMatch.exactIntConstantOrNull(ar.anchor()) == null) {
                    return false;
                }
                if (!isTier0Match(ar.anchor())
                        || !isTier0Match(ar.target())
                        || !isTier0Site(ar.target(), ar.action())) {
                    return false;
                }
            }
            for (SequenceRule sq : mr.sequenceRules()) {
                Op firstOp = InstructionMatch.exactOpcodeOrNull(sq.first());
                Op secondOp = InstructionMatch.exactOpcodeOrNull(sq.second());
                if (sq.strictRaw()
                        || firstOp == null
                        || secondOp == null
                        || !hasOneEncoding(firstOp)
                        || !hasOneEncoding(secondOp)) {
                    return false;
                }
                Op replaced;
                if (sq.kind() == SequenceActionKind.REPLACE_FIRST_OP) {
                    replaced = firstOp;
                } else if (sq.kind() == SequenceActionKind.REPLACE_SECOND_OP) {
                    replaced = secondOp;
                } else {
                    return false;
                }
                Op op = sq.op();
                if (op == null || op.size() != 1 || replaced.size() != 1) {
                    return false;
                }
            }
        }
        return true;
    }

    private @Nullable CompiledPoolFilter inferPoolFilter(List<FieldRule> fields, List<MethodRule> methods) {
        // Cannot skip if plan makes unconditional class-level changes
        if (classFlagsAdd != 0
                || classFlagsRemove != 0
                || newSuperclass != null
                || !addedInterfaces.isEmpty()
                || !removedInterfaces.isEmpty()
                || !replacedInterfaces.isEmpty()
                || classAnnotations != null
                || remap != null
                || !addedFields.isEmpty()
                || !addedMethods.isEmpty()
                || !removedFields.isEmpty()
                || !removedMethods.isEmpty()
                || forceMaxs
                || forceFrames) {
            return null;
        }
        CompiledPoolFilter combined = CompiledPoolFilter.NONE;
        for (FieldRule fr : fields) {
            String name = fr.selector().exactName();
            if (name == null) {
                return null;
            }
            combined = CompiledPoolFilter.or(combined, CompiledPoolFilter.utf8(name));
        }
        for (MethodRule mr : methods) {
            CompiledPoolFilter ruleFilter = null;
            if (mr.selector().exactName() != null) {
                ruleFilter = CompiledPoolFilter.utf8(mr.selector().exactName());
            } else if (mr.selector().names() != null) {
                ruleFilter = CompiledPoolFilter.utf8Any(mr.selector().names().toArray(String[]::new));
            }
            // Plans that only edit matched instructions can skip classes without those instructions
            boolean onlySites = mr.flagsAdd() == 0
                    && mr.flagsRemove() == 0
                    && mr.newDescriptor() == null
                    && mr.annotations() == null
                    && !mr.recomputeMaxs()
                    && !mr.recomputeFrames()
                    && mr.replaceBody() == null
                    && mr.delegate() == null
                    && mr.entryHooks().isEmpty()
                    && mr.returnHooks().isEmpty()
                    && mr.returnMaps().isEmpty()
                    && mr.cursors().isEmpty();
            if (onlySites) {
                CompiledPoolFilter sites = siteFilter(mr);
                if (sites != null && sites != CompiledPoolFilter.NONE) {
                    ruleFilter = ruleFilter == null ? sites : CompiledPoolFilter.and(ruleFilter, sites);
                }
            }
            if (ruleFilter == null) {
                return null;
            }
            combined = CompiledPoolFilter.or(combined, ruleFilter);
        }
        return combined == CompiledPoolFilter.NONE ? null : combined;
    }

    private static final class MutableAnnotationRule implements AnnotationEditor {

        final List<String[]> replacements = new ArrayList<>(2);
        final List<UnaryOperator<String>> mappers = new ArrayList<>(1);
        final ObjSet<String> removed = ObjSet.create(2);
        final Obj2ObjMap<String, String> descriptorReplacements = Obj2ObjMap.create(2);
        final List<AddedAnnotation> added = new ArrayList<>(2);

        @Override
        public AnnotationEditor replaceStringValue(String oldValue, String newValue) {
            replacements.add(new String[] { Objects.requireNonNull(oldValue), Objects.requireNonNull(newValue) });
            return this;
        }

        @Override
        public AnnotationEditor mapStringValues(UnaryOperator<String> mapper) {
            mappers.add(Objects.requireNonNull(mapper));
            return this;
        }

        @Override
        public AnnotationEditor remove(String annotationDescriptor) {
            removed.add(Descriptor.type(Objects.requireNonNull(annotationDescriptor)));
            return this;
        }

        @Override
        public AnnotationEditor replace(String oldDescriptor, String newDescriptor) {
            descriptorReplacements.put(Descriptor.type(Objects.requireNonNull(oldDescriptor)),
                    Descriptor.type(Objects.requireNonNull(newDescriptor)));
            return this;
        }

        @Override
        public AnnotationEditor add(String annotationDescriptor, boolean visible, Map<String, Object> values) {
            String desc = Descriptor.type(Objects.requireNonNull(annotationDescriptor));
            Map<String, Object> copy = values.isEmpty() ? Map.of() : Map.copyOf(new LinkedHashMap<>(values));
            added.add(new AddedAnnotation(desc, visible, copy));
            return this;
        }

        AnnotationRule freeze() {
            return new AnnotationRule(replacements.isEmpty() ? List.of() : List.copyOf(replacements),
                    mappers.isEmpty() ? List.of() : List.copyOf(mappers),
                    removed.isEmpty() ? Set.of() : Set.copyOf(removed.asSet()),
                    descriptorReplacements.isEmpty() ? Map.of() : Map.copyOf(descriptorReplacements.asMap()),
                    added.isEmpty() ? List.of() : List.copyOf(added));
        }

    }

    private static final class MutableRemapRule implements RemapEditor {

        final Obj2ObjMap<String, String> exactTypes = Obj2ObjMap.create();
        final List<String[]> prefixes = new ArrayList<>();
        final List<UnaryOperator<String>> mappers = new ArrayList<>();
        final Obj2ObjMap<String, String> methods = Obj2ObjMap.create();
        final Obj2ObjMap<String, String> fields = Obj2ObjMap.create();
        final List<UnaryOperator<String>> stringMappers = new ArrayList<>();
        final ObjSet<String> droppedInnerClasses = ObjSet.create();

        boolean remapStrings;

        @Override
        public RemapEditor type(String fromInternalName, String toInternalName) {
            exactTypes.put(fromInternalName, toInternalName);
            return this;
        }

        @Override
        public RemapEditor packagePrefix(String fromPrefix, String toPrefix) {
            prefixes.add(new String[] { fromPrefix, toPrefix });
            return this;
        }

        @Override
        public RemapEditor types(UnaryOperator<String> mapper) {
            mappers.add(mapper);
            return this;
        }

        @Override
        public RemapEditor methodName(String ownerInternalName, String oldName, String descriptor, String newName) {
            methods.put(ownerInternalName + '.' + oldName + descriptor, newName);
            return this;
        }

        @Override
        public RemapEditor fieldName(String ownerInternalName, String oldName, String descriptor, String newName) {
            fields.put(ownerInternalName + '.' + oldName + ':' + descriptor, newName);
            return this;
        }

        @Override
        public RemapEditor remapStringConstants(boolean enabled) {
            remapStrings = enabled;
            return this;
        }

        @Override
        public RemapEditor mapStringConstants(UnaryOperator<String> mapper) {
            stringMappers.add(Objects.requireNonNull(mapper));
            return this;
        }

        @Override
        public RemapEditor dropInnerClass(String internalName) {
            droppedInnerClasses.add(Descriptor.internalName(Objects.requireNonNull(internalName)));
            return this;
        }

        RemapRule freeze() {
            return new RemapRule(exactTypes.isEmpty() ? Map.of() : Map.copyOf(exactTypes.asMap()),
                    prefixes.isEmpty() ? List.of() : List.copyOf(prefixes),
                    mappers.isEmpty() ? List.of() : List.copyOf(mappers),
                    methods.isEmpty() ? Map.of() : Map.copyOf(methods.asMap()),
                    fields.isEmpty() ? Map.of() : Map.copyOf(fields.asMap()), remapStrings,
                    stringMappers.isEmpty() ? List.of() : List.copyOf(stringMappers),
                    droppedInnerClasses.isEmpty() ? Set.of() : Set.copyOf(droppedInnerClasses.asSet()));
        }

    }

    private static final class MutableFieldRule implements FieldEditor {

        final FieldSelector selector;

        int flagsAdd;
        int flagsRemove;
        @Nullable String newType;
        @Nullable MutableAnnotationRule annotations;
        boolean remove;

        MutableFieldRule(FieldSelector selector) {
            this.selector = selector;
        }

        @Override
        public FieldEditor addFlags(int flags) {
            flagsAdd |= flags;
            flagsRemove &= ~flags;
            return this;
        }

        @Override
        public FieldEditor removeFlags(int flags) {
            flagsRemove |= flags;
            flagsAdd &= ~flags;
            return this;
        }

        @Override
        public FieldEditor changeType(String newDescriptor) {
            this.newType = Descriptor.type(Objects.requireNonNull(newDescriptor, "newDescriptor"));
            return this;
        }

        @Override
        public FieldEditor annotations(Consumer<AnnotationEditor> edit) {
            if (annotations == null) {
                annotations = new MutableAnnotationRule();
            }
            edit.accept(annotations);
            return this;
        }

        @Override
        public FieldEditor remove() {
            remove = true;
            return this;
        }

        FieldRule freeze() {
            return new FieldRule(selector, flagsAdd, flagsRemove, newType,
                    annotations == null ? null : annotations.freeze(), remove);
        }

    }

    private static final class MutableMethodRule implements MethodEditor {

        final MethodSelector selector;

        final List<BiConsumer<MemberView.MethodView, CodeEmitter>> entryHooks = new ArrayList<>(1);
        final List<BiConsumer<InstructionView, CodeEmitter>> returnHooks = new ArrayList<>(1);
        final List<MapReturnSpec> returnMaps = new ArrayList<>(1);
        final List<SiteRule> siteRules = new ArrayList<>(2);
        final List<AfterRule> afterRules = new ArrayList<>(1);
        final List<SequenceRule> sequenceRules = new ArrayList<>(1);
        final List<BetweenRule> betweenRules = new ArrayList<>(1);
        final List<Supplier<CodeCursor>> cursors = new ArrayList<>(1);

        int flagsAdd;
        int flagsRemove;
        @Nullable String newDescriptor;
        @Nullable MutableAnnotationRule annotations;
        boolean recomputeMaxs;
        boolean recomputeFrames;
        @Nullable BiConsumer<MemberView.MethodView, CodeEmitter> replaceBody;
        @Nullable DelegateSpec delegate;

        MutableMethodRule(MethodSelector selector) {
            this.selector = selector;
        }

        @Override
        public MethodEditor addFlags(int flags) {
            flagsAdd |= flags;
            flagsRemove &= ~flags;
            return this;
        }

        @Override
        public MethodEditor removeFlags(int flags) {
            flagsRemove |= flags;
            flagsAdd &= ~flags;
            return this;
        }

        @Override
        public MethodEditor changeDescriptor(String newDescriptor) {
            this.newDescriptor = Objects.requireNonNull(newDescriptor, "newDescriptor");
            return this;
        }

        @Override
        public MethodEditor annotations(Consumer<AnnotationEditor> edit) {
            if (annotations == null) {
                annotations = new MutableAnnotationRule();
            }
            edit.accept(annotations);
            return this;
        }

        @Override
        public MethodEditor replaceBody(Consumer<CodeEmitter> body) {
            replaceBody = (_, code) -> body.accept(code);
            return this;
        }

        @Override
        public MethodEditor replaceBody(BiConsumer<MemberView.MethodView, CodeEmitter> body) {
            replaceBody = Objects.requireNonNull(body);
            return this;
        }

        @Override
        public MethodEditor delegateToStatic(String ownerInternalName, String methodName, String targetDescriptor) {
            delegate = new DelegateSpec(Descriptor.internalName(Objects.requireNonNull(ownerInternalName)),
                    Objects.requireNonNull(methodName), Objects.requireNonNull(targetDescriptor));
            return this;
        }

        @Override
        public MethodEditor recomputeMaxs() {
            recomputeMaxs = true;
            return this;
        }

        @Override
        public MethodEditor recomputeFrames() {
            recomputeFrames = true;
            return this;
        }

        @Override
        public MethodEditor atEntry(Consumer<CodeEmitter> emit) {
            entryHooks.add((_, code) -> emit.accept(code));
            return this;
        }

        @Override
        public MethodEditor atEntry(BiConsumer<MemberView.MethodView, CodeEmitter> emit) {
            entryHooks.add(Objects.requireNonNull(emit));
            return this;
        }

        @Override
        public MethodEditor beforeReturns(Consumer<CodeEmitter> emit) {
            returnHooks.add((_, code) -> emit.accept(code));
            return this;
        }

        @Override
        public MethodEditor beforeReturns(BiConsumer<InstructionView, CodeEmitter> emit) {
            returnHooks.add(Objects.requireNonNull(emit));
            return this;
        }

        @Override
        public MethodEditor mapReturnValue(String hookOwnerInternalName, String hookName, String hookDescriptor) {
            returnMaps.add(new MapReturnSpec(Descriptor.internalName(Objects.requireNonNull(hookOwnerInternalName)),
                    Objects.requireNonNull(hookName), Objects.requireNonNull(hookDescriptor)));
            return this;
        }

        @Override
        public SiteBuilder on(InstructionMatch match) {
            return new SiteBuilderImpl(this, Objects.requireNonNull(match), null, false, false, -1);
        }

        @Override
        public AfterBuilder after(InstructionMatch anchor) {
            return new AfterBuilderImpl(this, Objects.requireNonNull(anchor));
        }

        @Override
        public SequenceBuilder sequence(InstructionMatch first, InstructionMatch second) {
            return new SequenceBuilderImpl(this, Objects.requireNonNull(first), Objects.requireNonNull(second));
        }

        @Override
        public BetweenBuilder between(InstructionMatch start, InstructionMatch end) {
            return new BetweenBuilderImpl(this, Objects.requireNonNull(start), Objects.requireNonNull(end));
        }

        @Override
        public MethodEditor code(Supplier<CodeCursor> factory) {
            cursors.add(Objects.requireNonNull(factory));
            return this;
        }

        MethodRule freeze() {
            return new MethodRule(selector, flagsAdd, flagsRemove, newDescriptor,
                    annotations == null ? null : annotations.freeze(), recomputeMaxs, recomputeFrames, replaceBody,
                    delegate, entryHooks.isEmpty() ? List.of() : List.copyOf(entryHooks),
                    returnHooks.isEmpty() ? List.of() : List.copyOf(returnHooks),
                    returnMaps.isEmpty() ? List.of() : List.copyOf(returnMaps),
                    siteRules.isEmpty() ? List.of() : List.copyOf(siteRules),
                    afterRules.isEmpty() ? List.of() : List.copyOf(afterRules),
                    sequenceRules.isEmpty() ? List.of() : List.copyOf(sequenceRules),
                    betweenRules.isEmpty() ? List.of() : List.copyOf(betweenRules),
                    cursors.isEmpty() ? List.of() : List.copyOf(cursors));
        }

    }

    private static final class SiteBuilderImpl implements MethodEditor.SiteBuilder {

        private final MutableMethodRule owner;
        private final InstructionMatch match;
        private final @Nullable InstructionMatch anchor;
        private final boolean immediateNext;
        private final boolean strictRaw;
        private final int maxDistance;

        private int ordinal = -1;
        private boolean once;
        private int expectCount = -1;

        SiteBuilderImpl(MutableMethodRule owner, InstructionMatch match, @Nullable InstructionMatch anchor,
                boolean immediateNext, boolean strictRaw, int maxDistance) {
            this.owner = owner;
            this.match = match;
            this.anchor = anchor;
            this.immediateNext = immediateNext;
            this.strictRaw = strictRaw;
            this.maxDistance = maxDistance;
        }

        @Override
        public MethodEditor.SiteBuilder all() {
            ordinal = -1;
            once = false;
            return this;
        }

        @Override
        public MethodEditor.SiteBuilder first() {
            ordinal = 0;
            once = true;
            return this;
        }

        @Override
        public MethodEditor.SiteBuilder ordinal(int zeroBased) {
            if (zeroBased < 0) {
                throw new IllegalArgumentException("ordinal must be >= 0: " + zeroBased);
            }
            ordinal = zeroBased;
            once = true;
            return this;
        }

        @Override
        public MethodEditor.SiteBuilder once() {
            once = true;
            return this;
        }

        @Override
        public MethodEditor.SiteBuilder expect(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("expect must be >= 0: " + count);
            }
            expectCount = count;
            return this;
        }

        @Override
        public MethodEditor replaceWith(BiConsumer<InstructionView, CodeEmitter> emit) {
            return finish(SiteAction.of(SiteActionKind.REPLACE_EMIT, emit));
        }

        @Override
        public MethodEditor replaceWithOp(Op replacement) {
            return finish(SiteAction.of(SiteActionKind.REPLACE_OP, replacement));
        }

        @Override
        public MethodEditor replaceWithInt(int value) {
            return finish(new SiteAction(SiteActionKind.REPLACE_INT, null, null, value, null, null, null, null, false,
                    null, null));
        }

        @Override
        public MethodEditor replaceWithConstant(Object value) {
            return finish(new SiteAction(SiteActionKind.REPLACE_CONST, null, null, 0, value, null, null, null, false,
                    null, null));
        }

        @Override
        public MethodEditor insertBefore(BiConsumer<InstructionView, CodeEmitter> emit) {
            return finish(SiteAction.of(SiteActionKind.INSERT_BEFORE, emit));
        }

        @Override
        public MethodEditor insertAfter(BiConsumer<InstructionView, CodeEmitter> emit) {
            return finish(SiteAction.of(SiteActionKind.INSERT_AFTER, emit));
        }

        @Override
        public MethodEditor remove() {
            return finish(SiteAction.of(SiteActionKind.REMOVE));
        }

        @Override
        public MethodEditor nop() {
            return finish(SiteAction.of(SiteActionKind.NOP));
        }

        @Override
        public MethodEditor redirectCall(Op invokeOp, String callOwner, String name, String descriptor,
                boolean isInterface) {
            return finish(new SiteAction(SiteActionKind.REDIRECT_CALL, null, invokeOp, 0, null,
                    Descriptor.internalName(callOwner), name, descriptor, isInterface, null, null));
        }

        @Override
        public MethodEditor invertBranch() {
            return finish(SiteAction.of(SiteActionKind.INVERT_BRANCH));
        }

        @Override
        public MethodEditor wrapTryCatch(@Nullable String exceptionInternalName,
                BiConsumer<InstructionView, CodeEmitter> wrapBody, Consumer<CodeEmitter> handlerBody) {
            return finish(new SiteAction(SiteActionKind.WRAP_TRY_CATCH, wrapBody, null, 0, null, null, null, null,
                    false, exceptionInternalName == null ? null : Descriptor.internalName(exceptionInternalName),
                    handlerBody));
        }

        private MethodEditor finish(SiteAction action) {
            if (anchor == null) {
                owner.siteRules.add(new SiteRule(match, ordinal, once, expectCount, action));
            } else {
                owner.afterRules.add(new AfterRule(anchor, match, immediateNext, strictRaw, maxDistance, ordinal, once,
                        expectCount, action));
            }
            return owner;
        }

    }

    private static final class AfterBuilderImpl implements MethodEditor.AfterBuilder {

        private final MutableMethodRule owner;
        private final InstructionMatch anchor;

        private boolean strictRaw;
        private int maxDistance = -1;

        AfterBuilderImpl(MutableMethodRule owner, InstructionMatch anchor) {
            this.owner = owner;
            this.anchor = anchor;
        }

        @Override
        public MethodEditor.SiteBuilder next(InstructionMatch target) {
            return new SiteBuilderImpl(owner, target, anchor, true, strictRaw, 1);
        }

        @Override
        public MethodEditor.SiteBuilder nextMatching(InstructionMatch target) {
            return new SiteBuilderImpl(owner, target, anchor, false, strictRaw, maxDistance);
        }

        @Override
        public MethodEditor.AfterBuilder strictRaw() {
            strictRaw = true;
            return this;
        }

        @Override
        public MethodEditor.AfterBuilder within(int maxInstructions) {
            if (maxInstructions < 1) {
                throw new IllegalArgumentException("maxInstructions must be >= 1: " + maxInstructions);
            }
            maxDistance = maxInstructions;
            return this;
        }

    }

    private static final class SequenceBuilderImpl implements MethodEditor.SequenceBuilder {

        private final MutableMethodRule owner;
        private final InstructionMatch first;
        private final InstructionMatch second;

        private boolean strictRaw;
        private boolean once;

        SequenceBuilderImpl(MutableMethodRule owner, InstructionMatch first, InstructionMatch second) {
            this.owner = owner;
            this.first = first;
            this.second = second;
        }

        @Override
        public MethodEditor.SequenceBuilder strictRaw() {
            strictRaw = true;
            return this;
        }

        @Override
        public MethodEditor.SequenceBuilder once() {
            once = true;
            return this;
        }

        @Override
        public MethodEditor replaceBoth(BiConsumer<InstructionView, CodeEmitter> emitFirst,
                Consumer<CodeEmitter> emitSecond) {
            return add(SequenceActionKind.REPLACE_BOTH, emitFirst, emitSecond, null, null, 0);
        }

        @Override
        public MethodEditor replaceFirstWithOp(Op replacement) {
            return add(SequenceActionKind.REPLACE_FIRST_OP, null, null, null, replacement, 0);
        }

        @Override
        public MethodEditor replaceFirstWithInt(int value) {
            return add(SequenceActionKind.REPLACE_FIRST_INT, null, null, null, null, value);
        }

        @Override
        public MethodEditor replaceSecondWithOp(Op replacement) {
            return add(SequenceActionKind.REPLACE_SECOND_OP, null, null, null, replacement, 0);
        }

        @Override
        public MethodEditor replaceSecondWithInt(int value) {
            return add(SequenceActionKind.REPLACE_SECOND_INT, null, null, null, null, value);
        }

        @Override
        public MethodEditor replaceSecond(BiConsumer<InstructionView, CodeEmitter> emit) {
            return add(SequenceActionKind.REPLACE_SECOND_EMIT, null, null, emit, null, 0);
        }

        @Override
        public MethodEditor removeBoth() {
            return add(SequenceActionKind.REMOVE_BOTH, null, null, null, null, 0);
        }

        private MethodEditor add(SequenceActionKind kind, @Nullable BiConsumer<InstructionView, CodeEmitter> firstEmit,
                @Nullable Consumer<CodeEmitter> secondEmit,
                @Nullable BiConsumer<InstructionView, CodeEmitter> secondInsnEmit, @Nullable Op op, int value) {
            owner.sequenceRules.add(new SequenceRule(first, second, strictRaw, once, kind, firstEmit, secondEmit,
                    secondInsnEmit, op, value));
            return owner;
        }

    }

    private static final class BetweenBuilderImpl implements MethodEditor.BetweenBuilder {

        private final MutableMethodRule owner;
        private final InstructionMatch start;
        private final InstructionMatch end;

        private boolean inclusive = true;

        BetweenBuilderImpl(MutableMethodRule owner, InstructionMatch start, InstructionMatch end) {
            this.owner = owner;
            this.start = start;
            this.end = end;
        }

        @Override
        public MethodEditor.BetweenBuilder exclusive() {
            inclusive = false;
            return this;
        }

        @Override
        public MethodEditor dropInstructions() {
            return add(BetweenActionKind.DROP, null, null, false);
        }

        @Override
        public MethodEditor replaceWithNops() {
            return add(BetweenActionKind.NOP, null, null, false);
        }

        @Override
        public MethodEditor replaceWith(Consumer<CodeEmitter> replacement) {
            return add(BetweenActionKind.REPLACE, Objects.requireNonNull(replacement), null, false);
        }

        @Override
        public MethodEditor liftTo(CodeCapture capture, boolean abortOnLabel) {
            return add(BetweenActionKind.LIFT, null, Objects.requireNonNull(capture), abortOnLabel);
        }

        private MethodEditor add(BetweenActionKind kind, @Nullable Consumer<CodeEmitter> replacement,
                @Nullable CodeCapture capture, boolean abortOnLabel) {
            owner.betweenRules.add(new BetweenRule(start, end, inclusive, kind, replacement, capture, abortOnLabel));
            return owner;
        }

    }

}
