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

import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;
import com.cleanroommc.cleanroom.util.RelativelyOrdered;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Transforms classes as Cleanroom's game loader loads them.
 * <p>
 * There are two ways to write one.
 * <ul>
 *   <li>Implement {@code ClassTransformer} or extend {@code Shim}. Override {@link #targets()} or
 *       {@link #handles(ClassTarget)}, then {@link #plan()} when every class gets the same edits, or
 *       {@link #transform(ClassTarget, ClassEditor)} when the edits depend on the class.</li>
 *   <li>Call {@link #named(String)} and finish the builder with {@link Builder#edit(Consumer)} or
 *       {@link Builder#edit(BiConsumer)}.</li>
 * </ul>
 * <p>
 * Use {@link PoolFilter} to skip classes before decoding and {@link InstructionMatch} to select instructions
 * in a {@link TransformPlan}. {@link Descriptor} and {@link Access} supply JVM descriptors and access flags.
 * {@link ByteTransformer} is reserved for built-ins and the legacy bridge.
 * <p>
 * Implementations must be thread-safe and must never load game classes. Hierarchy queries go to
 * {@link ClassTarget#index()}. This API uses no ASM or JDK ClassFile types, because Cleanroom picks the backend that
 * applies the edits.
 */
public interface ClassTransformer extends RelativelyOrdered {

    /**
     * Starts building an immutable {@link ClassTransformer} with the given id.
     */
    static Builder named(String id) {
        return new Builder(Objects.requireNonNull(id, "id"));
    }

    /**
     * Standalone execution helper running a {@link ClassTransformer} directly over raw class bytes.
     */
    static byte[] apply(ClassTransformer transformer, byte[] bytes) {
        return TransformEngine.defaultEngine().apply(transformer, null, bytes);
    }

    /**
     * Standalone execution helper running a {@link ClassTransformer} over raw class bytes with an explicit target.
     */
    static byte[] apply(ClassTransformer transformer, @Nullable ClassTarget target, byte[] bytes) {
        return TransformEngine.defaultEngine().apply(transformer, target, bytes);
    }

    default Stage stage() {
        return Stage.AFTER_MIXIN;
    }

    /**
     * Cache key for the transformer's behavior. Return {@code null} when the transformer must run on every load
     * (for example, when it depends on external state or has side effects).
     */
    default @Nullable String signature() {
        return null;
    }

    /**
     * Exact internal class names this transformer targets, or {@code null} for dynamic matching via
     * {@link #handles(ClassTarget)}. When non-null, the loader indexes the transformer by these names and only
     * invokes {@link #handles(ClassTarget)} for matching classes.
     */
    default @Nullable Set<String> targets() {
        return null;
    }

    /**
     * Optional precompiled raw-byte constant-pool filter evaluated before invoking {@link #transform} or decoding
     * class bytes. Return {@code null} for no extra prefilter.
     */
    default @Nullable PoolFilter poolFilter() {
        return null;
    }

    /**
     * Dynamic match predicate. Asked only for classes passing {@link #targets()}.
     * Must be cheap, thread-safe, and free of game-class loading.
     */
    default boolean handles(ClassTarget target) {
        return true;
    }

    /**
     * Optional precompiled static {@link TransformPlan} for zero-allocation execution.
     * When non-null, the loader executes this plan directly without calling {@link #transform(ClassTarget, ClassEditor)}.
     */
    default @Nullable TransformPlan plan() {
        return null;
    }

    /**
     * Records transformation edits for {@code target} onto a reusable thread-local {@link ClassEditor}.
     * Returning without recording any edits leaves the input bytes unchanged (exact array identity).
     */
    default void transform(ClassTarget target, ClassEditor editor) { }

    enum Stage {

        /**
         * After the rename and pre-Mixin byte transformers.
         */
        BEFORE_MIXIN,
        /**
         * After post-Mixin byte transformers and before the LAST band.
         */
        BEFORE_LAST,
        /**
         * After all byte transformers, including Mixin.
         */
        AFTER_MIXIN

    }

    final class Builder {

        private final String id;

        private Stage stage = Stage.AFTER_MIXIN;
        private @Nullable String signature;
        private @Nullable Set<String> before;
        private @Nullable Set<String> after;
        private @Nullable Set<String> targets;
        private @Nullable Predicate<ClassTarget> predicate;
        private @Nullable PoolFilter poolFilter;

        private Builder(String id) {
            this.id = id;
        }

        private static Set<String> append(@Nullable Set<String> set, Collection<String> values) {
            if (set == null) {
                set = new LinkedHashSet<>();
            }
            for (String value : values) {
                set.add(Objects.requireNonNull(value));
            }
            return set;
        }

        private static Set<String> copyOrEmpty(@Nullable Set<String> set) {
            return set == null ? Set.of() : Set.copyOf(set);
        }

        public Builder stage(Stage stage) {
            this.stage = Objects.requireNonNull(stage, "stage");
            return this;
        }

        public Builder beforeMixin() {
            return stage(Stage.BEFORE_MIXIN);
        }

        public Builder beforeLast() {
            return stage(Stage.BEFORE_LAST);
        }

        public Builder afterMixin() {
            return stage(Stage.AFTER_MIXIN);
        }

        public Builder signature(@Nullable String signature) {
            this.signature = signature;
            return this;
        }

        public Builder before(String... ids) {
            before = append(before, Arrays.asList(ids));
            return this;
        }

        public Builder after(String... ids) {
            after = append(after, Arrays.asList(ids));
            return this;
        }

        public Builder targets(String... internalNames) {
            targets = append(targets, Arrays.asList(internalNames));
            return this;
        }

        public Builder targets(Collection<String> internalNames) {
            targets = append(targets, internalNames);
            return this;
        }

        public Builder when(Predicate<ClassTarget> match) {
            Objects.requireNonNull(match, "match");
            predicate = predicate == null ? match : predicate.and(match);
            return this;
        }

        public Builder requirePool(PoolFilter filter) {
            Objects.requireNonNull(filter, "filter");
            poolFilter = poolFilter == null ? filter : poolFilter.and(filter);
            return this;
        }

        /**
         * Builds a transformer that applies the same {@link TransformPlan} to every class.
         */
        public ClassTransformer edit(Consumer<ClassEditor> recipe) {
            return built(TransformPlan.build(recipe), null);
        }

        /**
         * Freezes this transformer using a dynamic per-target edit callback.
         */
        public ClassTransformer edit(BiConsumer<ClassTarget, ClassEditor> recipe) {
            return built(null, Objects.requireNonNull(recipe, "recipe"));
        }

        /**
         * Freezes this transformer using an already-built {@link TransformPlan}.
         */
        public ClassTransformer plan(TransformPlan plan) {
            return built(Objects.requireNonNull(plan, "plan"), null);
        }

        private ClassTransformer built(@Nullable TransformPlan plan,
                @Nullable BiConsumer<ClassTarget, ClassEditor> dynamicEdit) {
            return new Built(id, stage, signature, copyOrEmpty(before), copyOrEmpty(after),
                    targets == null ? null : Set.copyOf(targets), predicate, poolFilter, plan, dynamicEdit);
        }

    }

    /**
     * Immutable built instance returned by {@link Builder}.
     */
    record Built(String id,
            Stage stage,
            @Nullable String signature,
            Set<String> before,
            Set<String> after,
            @Nullable Set<String> targets,
            @Nullable Predicate<ClassTarget> predicate,
            @Nullable PoolFilter poolFilter,
            @Nullable TransformPlan plan,
            @Nullable BiConsumer<ClassTarget, ClassEditor> dynamicEdit) implements ClassTransformer {

        @Override
        public boolean handles(ClassTarget target) {
            if (targets != null && !targets.contains(target.name())) {
                return false;
            }
            return predicate == null || predicate.test(target);
        }

        @Override
        public void transform(ClassTarget target, ClassEditor editor) {
            if (dynamicEdit != null) {
                dynamicEdit.accept(target, editor);
            }
        }

    }

}
