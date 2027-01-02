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
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.transform.MemberView;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Immutable compiled representation of all edits recorded against a {@code ClassEditor}.
 * Carries precomputed routing metadata (backend, conservative frame mode, and auto-inferred pool filter).
 */
public final class CompiledPlan {

    public static final CompiledPlan EMPTY = new CompiledPlan(0, 0, null, List.of(), List.of(), List.of(), null, null,
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), false, false, false, true, false,
            FrameMode.NONE, null);

    public final int classFlagsAdd;
    public final int classFlagsRemove;
    public final @Nullable String newSuperclass;
    public final List<String> addedInterfaces;
    public final List<String> removedInterfaces;
    public final List<String[]> replacedInterfaces;
    public final @Nullable AnnotationRule classAnnotations;
    public final @Nullable RemapRule remap;
    public final List<AddedField> addedFields;
    public final List<Predicate<MemberView.FieldView>> removedFields;
    public final List<FieldRule> fieldRules;
    public final List<AddedMethod> addedMethods;
    public final List<MethodRemoval> removedMethods;
    public final List<MethodRule> methodRules;
    public final boolean forceMaxs;
    public final boolean forceFrames;
    /**
     * Whether {@link SurgicalPatcher} may take this plan.
     */
    public final boolean surgical;
    /**
     * Whether {@link ClassFileBackend} may take this plan. It only removes and edits members.
     */
    public final boolean memberOnly;
    public final FrameMode frameMode;
    public final @Nullable CompiledPoolFilter impliedPoolFilter;
    final boolean preserveFrames;
    final boolean testsMembers;
    final int requiredOpcode;

    CompiledPlan(int classFlagsAdd, int classFlagsRemove, @Nullable String newSuperclass, List<String> addedInterfaces,
            List<String> removedInterfaces, List<String[]> replacedInterfaces,
            @Nullable AnnotationRule classAnnotations, @Nullable RemapRule remap, List<AddedField> addedFields,
            List<Predicate<MemberView.FieldView>> removedFields, List<FieldRule> fieldRules,
            List<AddedMethod> addedMethods, List<MethodRemoval> removedMethods, List<MethodRule> methodRules,
            boolean forceMaxs, boolean forceFrames, boolean preserveFrames, boolean surgical, boolean memberOnly,
            FrameMode frameMode, @Nullable CompiledPoolFilter impliedPoolFilter) {
        this.classFlagsAdd = classFlagsAdd;
        this.classFlagsRemove = classFlagsRemove;
        this.newSuperclass = newSuperclass;
        this.addedInterfaces = addedInterfaces;
        this.removedInterfaces = removedInterfaces;
        this.replacedInterfaces = replacedInterfaces;
        this.classAnnotations = classAnnotations;
        this.remap = remap;
        this.addedFields = addedFields;
        this.removedFields = removedFields;
        this.fieldRules = fieldRules;
        this.addedMethods = addedMethods;
        this.removedMethods = removedMethods;
        this.methodRules = methodRules;
        this.forceMaxs = forceMaxs;
        this.forceFrames = forceFrames;
        this.preserveFrames = preserveFrames;
        this.surgical = surgical;
        this.memberOnly = memberOnly;
        this.frameMode = frameMode;
        this.impliedPoolFilter = impliedPoolFilter;
        testsMembers = testsMembers(removedFields, fieldRules, removedMethods, methodRules);
        requiredOpcode = remap == null && !forceFrames && !forceMaxs && methodRules.size() == 1
                ? methodRules.getFirst().requiredOpcode()
                : -1;
    }

    private static boolean testsMembers(List<?> removedFields, List<FieldRule> fieldRules,
            List<MethodRemoval> removedMethods, List<MethodRule> methodRules) {
        if (!removedFields.isEmpty()) {
            return true;
        }
        for (FieldRule rule : fieldRules) {
            if (rule.selector().predicate() != null) {
                return true;
            }
        }
        for (MethodRemoval removal : removedMethods) {
            if (removal.predicate() != null) {
                return true;
            }
        }
        for (MethodRule rule : methodRules) {
            if (rule.selector().predicate() != null) {
                return true;
            }
        }
        return false;
    }

    public boolean isEmpty() {
        return this == EMPTY;
    }

    public @Nullable CompiledPoolFilter impliedPoolFilter() {
        return impliedPoolFilter;
    }

    /**
     * Produces a concise human-readable summary of the edits encoded in this plan, for logs and crash reports.
     */
    public String describe() {
        if (isEmpty()) {
            return "no-op";
        }
        List<String> parts = new ArrayList<>();
        if (classFlagsAdd != 0) {
            parts.add("+flags(0x" + Integer.toHexString(classFlagsAdd) + ")");
        }
        if (classFlagsRemove != 0) {
            parts.add("-flags(0x" + Integer.toHexString(classFlagsRemove) + ")");
        }
        if (newSuperclass != null) {
            parts.add("super=" + newSuperclass);
        }
        for (String iface : addedInterfaces) {
            parts.add("+iface " + iface);
        }
        for (String iface : removedInterfaces) {
            parts.add("-iface " + iface);
        }
        for (String[] pair : replacedInterfaces) {
            parts.add("replaceIface " + pair[0] + "->" + pair[1]);
        }
        if (classAnnotations != null) {
            parts.add("classAnnotations");
        }
        if (remap != null) {
            parts.add("remap");
        }
        for (AddedField af : addedFields) {
            parts.add(switch (af.policy()) {
                case ADD_STRICT -> "+field " + af.name() + ':' + af.type();
                case ADD_IF_ABSENT -> "+field? " + af.name() + ':' + af.type();
                case REPLACE_STRICT -> "replaceField " + af.name() + ':' + af.type();
                case PUT -> "putField " + af.name() + ':' + af.type();
                case ADD_IF_NAME_ABSENT -> "+fieldName? " + af.name() + ':' + af.type();
            });
        }
        if (!removedFields.isEmpty()) {
            parts.add("-fields(" + removedFields.size() + ")");
        }
        for (FieldRule fr : fieldRules) {
            String target = fr.selector().exactName() != null ? fr.selector().exactName() : "<predicate>";
            parts.add((fr.remove() ? "-field " : "editField ") + target);
        }
        for (AddedMethod am : addedMethods) {
            parts.add(switch (am.policy()) {
                case ADD_STRICT -> "+method " + am.name() + am.type();
                case ADD_IF_ABSENT -> "+method? " + am.name() + am.type();
                case ADD_IF_NAME_ABSENT -> "+methodName? " + am.name() + am.type();
                case REPLACE_STRICT -> "replaceMethod " + am.name() + am.type();
                case PUT -> "putMethod " + am.name() + am.type();
            });
        }
        for (MethodRemoval rm : removedMethods) {
            parts.add("-method " + (rm.name() != null ? rm.name() : "<predicate>"));
        }
        for (MethodRule mr : methodRules) {
            String target;
            if (mr.selector().allMethods()) {
                target = "*";
            } else if (mr.selector().exactName() != null) {
                target = mr.selector().exactName()
                        + (mr.selector().exactDescriptor() != null ? mr.selector().exactDescriptor() : "");
            } else if (mr.selector().names() != null) {
                target = String.join("|", mr.selector().names());
            } else {
                target = "<predicate>";
            }
            parts.add("editMethod " + target);
        }
        if (forceFrames) {
            parts.add("recomputeFrames");
        } else if (forceMaxs) {
            parts.add("recomputeMaxs");
        }
        return String.join(", ", parts);
    }

    public enum FrameMode {

        NONE,
        COMPUTE_MAXS,
        COMPUTE_FRAMES

    }

    /**
     * Explicit conflict policy for field/method additions and replacements.
     */
    public enum MemberPolicy {

        /**
         * Add only if absent; throw {@link IllegalStateException} if already present.
         */
        ADD_STRICT,
        /**
         * Add only if exact (name, desc) is absent; skip and log at debug otherwise.
         */
        ADD_IF_ABSENT,
        /**
         * Add only if no overload with the same name exists; skip and log at debug otherwise.
         */
        ADD_IF_NAME_ABSENT,
        /**
         * Replace only if present; throw {@link IllegalStateException} if absent.
         */
        REPLACE_STRICT,
        /**
         * Upsert: replace if present, otherwise add.
         */
        PUT

    }

    public enum SiteActionKind {

        REPLACE_EMIT,
        REPLACE_OP,
        REPLACE_INT,
        REPLACE_CONST,
        INSERT_BEFORE,
        INSERT_AFTER,
        REMOVE,
        NOP,
        REDIRECT_CALL,
        INVERT_BRANCH,
        WRAP_TRY_CATCH

    }

    public enum SequenceActionKind {

        REPLACE_BOTH,
        REPLACE_FIRST_OP,
        REPLACE_FIRST_INT,
        REPLACE_SECOND_OP,
        REPLACE_SECOND_INT,
        REPLACE_SECOND_EMIT,
        REMOVE_BOTH

    }

    public enum BetweenActionKind {

        DROP,
        NOP,
        REPLACE,
        LIFT

    }

    /**
     * Checks whether a single method can be matched by this rule.
     */
    public record MethodSelector(@Nullable String exactName,
            @Nullable String exactDescriptor,
            @Nullable Set<String> names,
            @Nullable Predicate<MemberView.MethodView> predicate,
            boolean allMethods) {

        private static final byte[] EMPTY_BYTES = new byte[0];

        public boolean matches(String name, String descriptor, int flags) {
            if (allMethods) {
                return true;
            }
            if (exactName != null) {
                return exactName.equals(name) && (exactDescriptor == null || exactDescriptor.equals(descriptor));
            }
            if (names != null) {
                return names.contains(name);
            }
            return predicate != null
                    && predicate.test(new MemberView.MethodView(flags, name, descriptor, List.of(), EMPTY_BYTES, -1,
                            0));
        }

        public boolean matches(MemberView.MethodView view) {
            return predicate != null ? predicate.test(view) : matches(view.name(), view.descriptor(), view.flags());
        }

    }

    public record FieldSelector(@Nullable String exactName,
            @Nullable String exactDescriptor,
            @Nullable Predicate<MemberView.FieldView> predicate) {

        public boolean matches(String name, String descriptor, int flags) {
            if (exactName != null) {
                return exactName.equals(name) && (exactDescriptor == null || exactDescriptor.equals(descriptor));
            }
            return predicate != null && predicate.test(new MemberView.FieldView(flags, name, descriptor, List.of()));
        }

        public boolean matches(MemberView.FieldView view) {
            return predicate != null ? predicate.test(view) : matches(view.name(), view.descriptor(), view.flags());
        }

    }

    public record AddedAnnotation(String descriptor, boolean visible, Map<String, Object> values) { }

    public record AnnotationRule(List<String[]> stringReplacements,
            List<UnaryOperator<String>> stringMappers,
            Set<String> removedDescriptors,
            Map<String, String> descriptorReplacements,
            List<AddedAnnotation> addedAnnotations) {

        public boolean isEmpty() {
            return stringReplacements.isEmpty()
                    && stringMappers.isEmpty()
                    && removedDescriptors.isEmpty()
                    && descriptorReplacements.isEmpty()
                    && addedAnnotations.isEmpty();
        }

        public @Nullable String rewriteDescriptor(String descriptor) {
            return descriptorReplacements.isEmpty() ? null : descriptorReplacements.get(descriptor);
        }

        public @Nullable String rewriteString(String original) {
            String current = original;
            boolean changed = false;
            for (String[] pair : stringReplacements) {
                if (current.equals(pair[0])) {
                    current = pair[1];
                    changed = true;
                }
            }
            for (UnaryOperator<String> mapper : stringMappers) {
                String next = mapper.apply(current);
                if (!next.equals(current)) {
                    current = next;
                    changed = true;
                }
            }
            return changed ? current : null;
        }

    }

    public record RemapRule(Map<String, String> exactTypes,
            List<String[]> packagePrefixes,
            List<UnaryOperator<String>> typeMappers,
            Map<String, String> methodNames,
            Map<String, String> fieldNames,
            boolean remapStrings,
            List<UnaryOperator<String>> stringMappers,
            Set<String> droppedInnerClasses) {

        public String mapType(String internalName) {
            String current = exactTypes.getOrDefault(internalName, internalName);
            for (String[] prefix : packagePrefixes) {
                if (current.startsWith(prefix[0])) {
                    current = prefix[1] + current.substring(prefix[0].length());
                    break;
                }
            }
            for (UnaryOperator<String> mapper : typeMappers) {
                current = mapper.apply(current);
            }
            return current;
        }

        public @Nullable String mapStringValue(String value) {
            String current = remapStrings ? mapType(value) : value;
            boolean changed = !current.equals(value);
            for (UnaryOperator<String> mapper : stringMappers) {
                String next = mapper.apply(current);
                if (!next.equals(current)) {
                    current = next;
                    changed = true;
                }
            }
            return changed ? current : null;
        }

    }

    public record AddedField(String name, String type, int flags, MemberPolicy policy, @Nullable String replaceOldType)
            implements Named {

        public String matchKey() {
            String match = replaceOldType != null ? replaceOldType : type;
            return name + ':' + match;
        }

    }

    public record AddedMethod(String name,
            String type,
            int flags,
            MemberPolicy policy,
            @Nullable CodeCapture requireCapture,
            @Nullable AnnotationRule annotations,
            Consumer<CodeEmitter> body) implements Named { }

    public record MethodRemoval(@Nullable String name,
            @Nullable String descriptor,
            @Nullable Predicate<MemberView.MethodView> predicate) { }

    public record FieldRule(FieldSelector selector,
            int flagsAdd,
            int flagsRemove,
            @Nullable String newType,
            @Nullable AnnotationRule annotations,
            boolean remove) { }

    public record MethodRule(MethodSelector selector,
            int flagsAdd,
            int flagsRemove,
            @Nullable String newDescriptor,
            @Nullable AnnotationRule annotations,
            boolean recomputeMaxs,
            boolean recomputeFrames,
            @Nullable BiConsumer<MemberView.MethodView, CodeEmitter> replaceBody,
            @Nullable DelegateSpec delegate,
            List<BiConsumer<MemberView.MethodView, CodeEmitter>> entryHooks,
            List<BiConsumer<InstructionView, CodeEmitter>> returnHooks,
            List<MapReturnSpec> returnMaps,
            List<SiteRule> siteRules,
            List<AfterRule> afterRules,
            List<SequenceRule> sequenceRules,
            List<BetweenRule> betweenRules,
            List<Supplier<CodeCursor>> cursors) {

        public boolean hasBodyEdits() {
            return replaceBody != null
                    || delegate != null
                    || !entryHooks.isEmpty()
                    || !returnHooks.isEmpty()
                    || !returnMaps.isEmpty()
                    || !siteRules.isEmpty()
                    || !afterRules.isEmpty()
                    || !sequenceRules.isEmpty()
                    || !betweenRules.isEmpty()
                    || !cursors.isEmpty();
        }

        // A missing call rules out the entire body only when every sequence needs the same opcode
        private int requiredOpcode() {
            if (sequenceRules.isEmpty()
                    || recomputeFrames
                    || recomputeMaxs
                    || replaceBody != null
                    || delegate != null
                    || !entryHooks.isEmpty()
                    || !returnHooks.isEmpty()
                    || !returnMaps.isEmpty()
                    || !siteRules.isEmpty()
                    || !afterRules.isEmpty()
                    || !betweenRules.isEmpty()
                    || !cursors.isEmpty()) {
                return -1;
            }
            int opcode = -1;
            for (SequenceRule rule : sequenceRules) {
                if (!(rule.first() instanceof InstructionMatch.KindMatch
                                || rule.first() instanceof InstructionMatch.ExactOp)
                        || !(rule.second() instanceof InstructionMatch.MemberMatch call)
                        || call.op() == null
                        || !call.op().isInvoke()
                        || (opcode != -1 && opcode != call.op().bytecode())) {
                    return -1;
                }
                opcode = call.op().bytecode();
            }
            return opcode;
        }

    }

    public record DelegateSpec(String owner, String name, String targetType) implements Named { }

    public record MapReturnSpec(String owner, String name, String type) implements Named { }

    public record SiteAction(SiteActionKind kind,
            @Nullable BiConsumer<InstructionView, CodeEmitter> emitter,
            @Nullable Op op,
            int intValue,
            @Nullable Object constant,
            @Nullable String owner,
            @Nullable String memberName,
            @Nullable String methodType,
            boolean isInterface,
            @Nullable String exceptionType,
            @Nullable Consumer<CodeEmitter> handlerBody) {

        static SiteAction of(SiteActionKind kind) {
            return new SiteAction(kind, null, null, 0, null, null, null, null, false, null, null);
        }

        static SiteAction of(SiteActionKind kind, BiConsumer<InstructionView, CodeEmitter> emitter) {
            return new SiteAction(kind, emitter, null, 0, null, null, null, null, false, null, null);
        }

        static SiteAction of(SiteActionKind kind, Op op) {
            return new SiteAction(kind, null, op, 0, null, null, null, null, false, null, null);
        }

    }

    public record SiteRule(InstructionMatch match,
            int ordinal, // -1 for all, >= 0 for specific ordinal
            boolean once,
            int expectCount, // -1 if unconstrained
            SiteAction action) { }

    public record AfterRule(InstructionMatch anchor,
            InstructionMatch target,
            boolean immediateNext,
            boolean strictRaw,
            int maxDistance, // -1 for unbounded
            int ordinal, // -1 for all, >= 0 for specific ordinal
            boolean once,
            int expectCount,
            SiteAction action) { }

    public record SequenceRule(InstructionMatch first,
            InstructionMatch second,
            boolean strictRaw,
            boolean once,
            SequenceActionKind kind,
            @Nullable BiConsumer<InstructionView, CodeEmitter> firstEmit,
            @Nullable Consumer<CodeEmitter> secondEmit,
            @Nullable BiConsumer<InstructionView, CodeEmitter> secondInsnEmit,
            @Nullable Op op,
            int intValue) { }

    public record BetweenRule(InstructionMatch start,
            InstructionMatch end,
            boolean inclusive,
            BetweenActionKind kind,
            @Nullable Consumer<CodeEmitter> replacement,
            @Nullable CodeCapture capture,
            boolean abortOnLabel) { }

}
