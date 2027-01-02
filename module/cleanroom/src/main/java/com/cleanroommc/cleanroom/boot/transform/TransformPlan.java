/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.PlanRecorder;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;

import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * An immutable, precompiled transformation plan.
 * <p>
 * Build once during construction via {@link #build(Consumer)} and return from {@link ClassTransformer#plan()},
 * or use via {@link ClassTransformer.Builder#edit(Consumer)}.
 */
public final class TransformPlan {

    private static final TransformPlan EMPTY = new TransformPlan(CompiledPlan.EMPTY);

    private final CompiledPlan compiled;

    private TransformPlan(CompiledPlan compiled) {
        this.compiled = compiled;
    }

    public static TransformPlan empty() {
        return EMPTY;
    }

    public static TransformPlan build(Consumer<ClassEditor> recipe) {
        Objects.requireNonNull(recipe, "recipe");
        PlanRecorder recorder = new PlanRecorder();
        recipe.accept(recorder);
        CompiledPlan plan = recorder.compile();
        return plan.isEmpty() ? EMPTY : new TransformPlan(plan);
    }

    public boolean isEmpty() {
        return compiled.isEmpty();
    }

    /**
     * Returns an auto-inferred conservative {@link PoolFilter} when every rule implies a constant-pool symbol,
     * or {@code null} when no filter can be safely inferred.
     */
    public @Nullable PoolFilter impliedPoolFilter() {
        var f = compiled.impliedPoolFilter();
        return f == null ? null : PoolFilter.ofCompiled(f);
    }

    /**
     * Applies this plan to class bytes with the default engine.
     * Returns the exact input {@code byte[]} reference when no edits apply.
     */
    public byte[] apply(byte[] bytes) {
        return TransformEngine.defaultEngine().apply(compiled, bytes);
    }

    public CompiledPlan unwrap() {
        return compiled;
    }

}
