/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import java.util.Objects;

/**
 * Boolean operations on {@code T}. Implement {@link #and}, {@link #or} and {@link #not}. The interface supplies the
 * rest.
 *
 * @param <T> the concrete logical type
 */
public interface Logical<T extends Logical<T>> {

    /**
     * Reduces all {@code items} with {@link #and}, starting from {@code identity}.
     */
    @SafeVarargs
    static <T extends Logical<T>> T allOf(T identity, T... items) {
        T acc = Objects.requireNonNull(identity, "identity");
        for (T item : items) {
            acc = acc.and(Objects.requireNonNull(item, "item"));
        }
        return acc;
    }

    /**
     * Reduces all {@code items} with {@link #or}, starting from {@code identity}.
     */
    @SafeVarargs
    static <T extends Logical<T>> T anyOf(T identity, T... items) {
        T acc = Objects.requireNonNull(identity, "identity");
        for (T item : items) {
            acc = acc.or(Objects.requireNonNull(item, "item"));
        }
        return acc;
    }

    /**
     * Logical conjunction ({@code this && other}).
     */
    T and(T other);

    /**
     * Logical disjunction ({@code this || other}).
     */
    T or(T other);

    /**
     * Logical negation ({@code !this}).
     */
    T not();

    /**
     * Alias for {@link #not()}.
     */
    default T negate() {
        return not();
    }

    /**
     * Logical difference ({@code this && !other}).
     */
    default T andNot(T other) {
        return and(Objects.requireNonNull(other, "other").not());
    }

    /**
     * Exclusive disjunction ({@code (this && !other) || (!this && other)}).
     */
    default T xor(T other) {
        Objects.requireNonNull(other, "other");
        return and(other.not()).or(not().and(other));
    }

    /**
     * Negated conjunction ({@code !(this && other)}).
     */
    default T nand(T other) {
        return and(Objects.requireNonNull(other, "other")).not();
    }

    /**
     * Negated disjunction ({@code !(this || other)}).
     */
    default T nor(T other) {
        return or(Objects.requireNonNull(other, "other")).not();
    }

    /**
     * Material implication ({@code !this || other}).
     */
    default T implies(T other) {
        return not().or(Objects.requireNonNull(other, "other"));
    }

    /**
     * Logical equivalence/biconditional ({@code !(this ^ other)}).
     */
    default T xnor(T other) {
        return xor(Objects.requireNonNull(other, "other")).not();
    }

}
