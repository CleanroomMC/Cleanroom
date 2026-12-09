/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.TransformPlan;
import com.cleanroommc.cleanroom.boot.util.Boot;

import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Base for compatibility transformers that match a fixed set of exact internal class names.
 * Override {@link #transform(ClassTarget, ClassEditor)}, or pass a {@link TransformPlan} to the constructor.
 */
@Boot
public abstract class CompatibilityTransformer implements ClassTransformer {

    static final String MOD_HOOKS = "com/cleanroommc/cleanroom/compatibility/ModHooks";
    static final String CLIENT_HOOKS = "com/cleanroommc/cleanroom/compatibility/ModClientHooks";
    static final String COMPATIBILITY_HOOKS = "com/cleanroommc/cleanroom/compatibility/CompatibilityHooks";

    private final String id;
    private final Set<String> targets;
    private final @Nullable TransformPlan plan;

    protected CompatibilityTransformer(String id, String... targets) {
        this(id, Set.of(targets), (TransformPlan) null);
    }

    protected CompatibilityTransformer(String id, Collection<String> targets) {
        this(id, targets, (TransformPlan) null);
    }

    protected CompatibilityTransformer(String id, Consumer<ClassEditor> plan, String... targets) {
        this(id, Set.of(targets), TransformPlan.build(plan));
    }

    protected CompatibilityTransformer(String id, Collection<String> targets, Consumer<ClassEditor> plan) {
        this(id, targets, TransformPlan.build(plan));
    }

    private CompatibilityTransformer(String id, Collection<String> targets, @Nullable TransformPlan plan) {
        this.id = id;
        this.targets = Set.copyOf(targets);
        this.plan = plan;
    }

    @Override
    public final String id() {
        return id;
    }

    @Override
    public final Set<String> targets() {
        return targets;
    }

    @Override
    public final boolean handles(ClassTarget target) {
        return (target.source() == null || !target.source().cleanroomMod()) && targets.contains(target.name());
    }

    @Override
    public final @Nullable TransformPlan plan() {
        return plan;
    }

}
