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

import com.cleanroommc.cleanroom.boot.transform.ClassView;
import com.cleanroommc.cleanroom.boot.transform.MemberView;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.AnnotationRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.FieldRule;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodRemoval;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan.MethodRule;

import org.jspecify.annotations.Nullable;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What a plan does to the existing members of one class. Both parsing backends ask it, so they agree.
 * <p>
 * One instance serves one class. Each {@code keeps} call overwrites the answer of the one before.
 */
final class MemberEdits {

    private static final byte[] NO_CODE = new byte[0];

    private final CompiledPlan plan;
    /**
     * The class being read, for the plans whose predicates see members.
     */
    private final byte @Nullable [] input;

    int flags;
    String descriptor = "";
    @Nullable List<AnnotationRule> annotations;
    /**
     * The matched rules that rewrite the method's code.
     */
    @Nullable List<MethodRule> body;
    boolean recompute;
    private @Nullable ClassView view;

    MemberEdits(CompiledPlan plan, byte @Nullable [] input) {
        this.plan = plan;
        this.input = input;
    }

    /**
     * Whether the plan keeps this field. Sets {@link #flags}, {@link #descriptor} and {@link #annotations}.
     */
    boolean keepsField(int index, int access, String name, String type) {
        MemberView.FieldView member = plan.testsMembers
                ? new MemberView.FieldView(access & 0xFFFF, name, type, annotationsOf(true, index))
                : null;
        for (var predicate : plan.removedFields) {
            if (predicate.test(member)) {
                return false;
            }
        }
        flags = access;
        descriptor = type;
        annotations = null;
        for (FieldRule rule : plan.fieldRules) {
            if (rule.selector().predicate() == null
                    ? !rule.selector().matches(name, type, access)
                    : !rule.selector().matches(member)) {
                continue;
            }
            if (rule.remove()) {
                return false;
            }
            flags = (flags & ~rule.flagsRemove()) | rule.flagsAdd();
            if (rule.newType() != null) {
                descriptor = rule.newType();
            }
            if (rule.annotations() != null) {
                if (annotations == null) {
                    annotations = new ArrayList<>(1);
                }
                annotations.add(rule.annotations());
            }
        }
        return true;
    }

    /**
     * As {@link #keepsField}, and also sets {@link #body} and {@link #recompute}.
     */
    boolean keepsMethod(int index, int access, String name, String type) {
        MemberView.MethodView member = plan.testsMembers
                ? new MemberView.MethodView(access & 0xFFFF, name, type, annotationsOf(false, index), NO_CODE, -1, 0)
                : null;
        for (int i = 0; i < plan.removedMethods.size(); i++) {
            MethodRemoval removal = plan.removedMethods.get(i);
            if (removal.name() != null
                    && removal.name().equals(name)
                    && (removal.descriptor() == null || removal.descriptor().equals(type))) {
                return false;
            }
            if (removal.predicate() != null && removal.predicate().test(member)) {
                return false;
            }
        }
        flags = access;
        descriptor = type;
        annotations = null;
        body = null;
        recompute = false;
        for (int i = 0; i < plan.methodRules.size(); i++) {
            MethodRule rule = plan.methodRules.get(i);
            if (rule.selector().predicate() == null
                    ? !rule.selector().matches(name, type, access)
                    : !rule.selector().matches(member)) {
                continue;
            }
            if (rule.hasBodyEdits()) {
                if (plan.methodRules.size() == 1) {
                    body = plan.methodRules;
                } else {
                    if (body == null) {
                        body = new ArrayList<>(2);
                    }
                    body.add(rule);
                }
            }
            flags = (flags & ~rule.flagsRemove()) | rule.flagsAdd();
            if (rule.newDescriptor() != null) {
                descriptor = rule.newDescriptor();
            }
            if (rule.annotations() != null) {
                if (annotations == null) {
                    annotations = new ArrayList<>(1);
                }
                annotations.add(rule.annotations());
            }
            recompute |= rule.recomputeMaxs() || rule.recomputeFrames();
        }
        return true;
    }

    /**
     * A member's annotations, decoded only if a predicate reads them. Most predicates test names.
     */
    private List<MemberView.AnnotationView> annotationsOf(boolean field, int index) {
        return new AbstractList<>() {

            private @Nullable List<MemberView.AnnotationView> decoded;

            @Override
            public MemberView.AnnotationView get(int i) {
                return decoded().get(i);
            }

            @Override
            public int size() {
                return decoded().size();
            }

            private List<MemberView.AnnotationView> decoded() {
                if (decoded == null) {
                    if (view == null) {
                        view = ClassView.of(Objects.requireNonNull(input));
                    }
                    decoded = field ? view.fields().get(index).annotations() : view.methods().get(index).annotations();
                }
                return decoded;
            }

        };
    }

}
